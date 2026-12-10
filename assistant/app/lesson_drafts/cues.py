"""Cues and code steps: which narration sentence speaks each on-screen line and each beat of a code scene (BR-AIS-15, 16).

Cues are zero-based indexes into `split_sentences(narration)`. The writer composes them from the model's beats
(`beats.py`); these are the fallbacks for a scene with nothing to cue from (an author's new scene, an old draft) and
the rules for keeping cues through an edit.
"""

from typing import Any

from app.lesson_drafts.schemas import MAX_STEPS, code_lines
from app.lesson_drafts.sentences import split_sentences


def sentence_count(narration: str) -> int:
    return len(split_sentences(narration))


def spread(count: int, sentences: int) -> list[int]:
    """`count` items over `sentences` sentences, in order, as evenly as they go: the first on the first sentence."""
    return [i * sentences // count for i in range(count)] if count and sentences else []


def even_cues(lines: list[str], narration: str) -> list[int | None] | None:
    """One cue per line, spread over the narration; None when there is no line to cue."""
    if not lines:
        return None
    sentences = sentence_count(narration)
    return list(spread(len(lines), sentences)) if sentences else [None] * len(lines)


def even_steps(code: str | None, narration: str) -> list[dict[str, Any]] | None:
    """One `type` step per code line, spread over the narration; None when nothing is said to hang them on."""
    lines = code_lines(code)
    sentences = sentence_count(narration)
    if not lines or not sentences:
        return None
    # blank lines are not typed; a long sample keeps evenly spaced lines and always its last
    typed = [i for i, line in enumerate(lines) if line.strip()]
    if len(typed) > MAX_STEPS:
        typed = [typed[round(k * (len(typed) - 1) / (MAX_STEPS - 1))] for k in range(MAX_STEPS)]
    return [{"action": "type", "line": line, "cue": cue} for line, cue in zip(typed, spread(len(typed), sentences))]


def keep_cues(cues: list[int | None] | None, lines: list[str], narration: str) -> list[int | None] | None:
    """Cues after an author's edit: kept, with a cue past the last sentence set to null (shown at the scene's start);
    spread again when the number of lines no longer matches."""
    if not lines:
        return None
    if cues is None or len(cues) != len(lines):
        return even_cues(lines, narration)
    sentences = sentence_count(narration)
    return [c if c is not None and c < sentences else None for c in cues]


def keep_steps(steps: list[dict[str, Any]] | None, code: str | None, narration: str) -> list[dict[str, Any]] | None:
    """Steps after an edit: the ones that still fit, a cue past the last sentence moved to it; spread when none fit."""
    lines, sentences = code_lines(code), sentence_count(narration)
    if not steps or not sentences:
        return even_steps(code, narration)
    kept = []
    for step in steps:
        line = step.get("line")
        if not isinstance(line, int) or line >= len(lines):
            continue
        if step.get("action") == "focus" and (not step.get("text") or step["text"] not in lines[line]):
            continue
        kept.append({**step, "cue": min(step["cue"], sentences - 1)})
    return kept or even_steps(code, narration)

