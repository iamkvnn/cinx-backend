"""A scene's narration and cues composed from what the model wrote beat by beat (BR-AIS-15, 16).

The model writes each on-screen line with the words spoken as it appears, and each step of a code walk with its own
words. The narration is those words joined in screen order, and every cue is the index of the first sentence of its
beat: exact by construction, never matched afterwards. `compose` always returns a scene that fits the schema; what
the model got wrong in wording or order comes back as problems, which the writer sends back once before accepting.
"""

from typing import Any

from app.lesson_drafts.alignment import literal_problems, says
from app.lesson_drafts.cues import even_steps
from app.lesson_drafts.icons import library
from app.lesson_drafts.schemas import MAX_LABEL, MAX_STEPS, code_lines
from app.lesson_drafts.sentences import split_sentences


_ENDS = ".!?…"
_CLOSERS = "\"')]}”’»"


def _sentence(text: str) -> str:
    """One beat's words as whole sentences: spaces collapsed, a capital to start and a full stop to end, so a beat never
    runs into the next one's first sentence."""
    text = " ".join((text or "").split())
    if not text:
        return ""
    if text[0].islower():
        text = text[0].upper() + text[1:]
    if text.rstrip(_CLOSERS)[-1:] not in _ENDS:
        text += "."
    return text


def _flat(text: str) -> str:
    return "".join(text.split()).casefold().rstrip(";")


def join_beats(beats: list[str]) -> tuple[str, list[int | None]]:
    """The narration of the beats in order, and the index of each beat's first sentence (None for an empty beat)."""
    said: list[str] = []
    starts: list[int | None] = []
    for beat in beats:
        text = _sentence(beat)
        if not text:
            starts.append(None)
            continue
        before = len(split_sentences(" ".join(said)))
        said.append(text)
        # a beat the splitter joined to the one before starts on that sentence
        starts.append(min(before, len(split_sentences(" ".join(said))) - 1))
    return " ".join(said), starts


def _intro_outro(part: dict) -> tuple[str, str]:
    return part.get("intro") or "", part.get("outro") or ""


def _icon(raw: Any) -> str | None:
    """A picked icon id, or None when the library does not have it (BR-AIS-26)."""
    return raw if library().exists(raw) else None


def _points(part: dict, problems: list[str]) -> tuple[str, list[str], list[int | None], list[str | None]]:
    intro, outro = _intro_outro(part)
    points = [p for p in part.get("points") or [] if (p.get("line") or "").strip()]
    narration, starts = join_beats([intro, *(p.get("say") or "" for p in points), outro])
    lines = [p["line"].strip() for p in points]
    for n, point in enumerate(points, start=1):
        if not (point.get("say") or "").strip():
            problems.append(f"Line {n} (\"{point['line'][:60]}\") has nothing said with it: write its `say`")
        elif not says(point["line"], point["say"]):
            problems.append(f"Line {n} (\"{point['line'][:60]}\") is not what its `say` talks about: the words spoken "
                            "with a line must say that line")
    return narration, lines, starts[1:1 + len(points)], [_icon(p.get("icon")) for p in points]


def _code(part: dict, problems: list[str]) -> dict[str, Any]:
    intro, outro = _intro_outro(part)
    notice = part.get("notice") or {}
    code = part.get("code") or ""
    lines = code_lines(code)
    walk = [w for w in part.get("walk") or [] if (w.get("say") or "").strip()]
    focus = [f for f in part.get("focus") or [] if (f.get("say") or "").strip()]
    narration, starts = join_beats([intro, notice.get("say") or "", *(w["say"] for w in walk),
                                    *(f["say"] for f in focus), outro])
    shown = (notice.get("line") or "").strip()
    if shown and notice.get("say") and not says(shown, notice["say"]):
        problems.append("The line to notice is not what its `say` talks about")
    if shown and _flat(shown) and _flat(shown) in _flat(code):
        problems.append("The line to notice repeats the code: say in words what to notice in it")
        # if the retry repeats it too, the page shows no notice rather than the code twice
        shown = ""

    steps: list[dict[str, Any]] = []
    done = 0
    walk_starts = starts[2:2 + len(walk)]
    for n, (beat, start) in enumerate(zip(walk, walk_starts), start=1):
        upto = min(beat.get("to_line") or 0, len(lines))
        if upto <= done:
            problems.append(f"Walk step {n} goes to line {beat.get('to_line')}, which an earlier step already typed: "
                            "each walk step goes further down the code")
            continue
        steps += [{"action": "type", "line": i, "cue": start} for i in range(done, upto) if lines[i].strip()]
        done = upto
    if not walk:
        problems.append("The code has no walk: say how it is typed in, line by line")
    elif done < len(lines):
        problems.append(f"The walk stops at line {done} of {len(lines)}: the last walk step goes to the last line")
        # the rest is typed with the last step, so the code is never left half drawn
        last = next((s for s in reversed(walk_starts) if s is not None), 0)
        steps += [{"action": "type", "line": i, "cue": last} for i in range(done, len(lines)) if lines[i].strip()]
    if not steps:
        steps = even_steps(code, narration) or []
    typed = [s for s in steps if s["action"] == "type"]
    room = MAX_STEPS - min(len(focus), 3)
    if len(typed) > room:
        # a long sample keeps evenly spaced lines and always its last
        typed = [typed[round(k * (len(typed) - 1) / (room - 1))] for k in range(room)]

    focused: list[dict[str, Any]] = []
    for n, (beat, start) in enumerate(zip(focus, starts[2 + len(walk):2 + len(walk) + len(focus)]), start=1):
        text = (beat.get("text") or "").strip()
        line = (beat.get("line") or 0) - 1
        if text and not (0 <= line < len(lines) and text in lines[line]):
            # the same text on another line is the line it meant: an exact match, not a guess
            line = next((i for i, l in enumerate(lines) if text in l), -1)
        if not text or line < 0:
            problems.append(f"Highlight {n} (\"{text[:40]}\") is not in the code: `text` must be copied from the line")
            continue
        if not says(f"{text} {beat.get('label') or ''}", beat["say"]):
            problems.append(f"Highlight {n} (\"{text[:40]}\") is not what its `say` talks about")
        step: dict[str, Any] = {"action": "focus", "line": line, "text": text[:120], "cue": start or 0}
        if (beat.get("label") or "").strip():
            step["label"] = beat["label"].strip()[:MAX_LABEL]
        focused.append(step)
    problems += literal_problems(code, narration)
    return {"lines": [shown] if shown else [], "cues": [starts[1]] if shown else None, "code": code,
            "narration": narration, "steps": typed + focused[:3] or None}


def compose(kind: str, part: dict[str, Any]) -> tuple[dict[str, Any], list[str]]:
    """The stored content of a scene (lines, code, columns, narration, cues, steps) from the model's beats, and what is
    wrong with its wording or order."""
    problems: list[str] = []
    if kind == "title":
        narration, _ = join_beats([part.get("intro") or ""])
        subtitle = (part.get("subtitle") or "").strip()
        return {"lines": [subtitle] if subtitle else [], "narration": narration,
                "cues": [0 if narration else None] if subtitle else None, "code": None, "columns": None,
                "steps": None}, problems
    if kind == "code":
        return {**_code(part, problems), "columns": None}, problems
    if kind == "compare":
        intro, outro = _intro_outro(part)
        columns = part.get("columns") or []
        narration, _ = join_beats([intro, *(c.get("say") or "" for c in columns), outro])
        for n, column in enumerate(columns, start=1):
            shown = f"{column.get('title') or ''} {' '.join(column.get('items') or [])}"
            if not (column.get("say") or "").strip() or not says(shown, column["say"]):
                problems.append(f"Column {n} (\"{(column.get('title') or '')[:40]}\") is not what its `say` talks about")
        return {"lines": [], "narration": narration, "cues": None, "code": None, "steps": None,
                "columns": [{"title": c.get("title") or "", "items": c.get("items") or [],
                             **({"icon": c["icon"]} if _icon(c.get("icon")) else {})} for c in columns]}, problems
    narration, lines, cues, icons = _points(part, problems)
    return {"lines": lines, "narration": narration, "cues": cues if lines else None, "code": None, "columns": None,
            "icons": icons if any(icons) else None, "steps": None}, problems
