"""Whether what a scene says matches what it shows: the writer's check before it accepts a scene, and the eval's metric.

Lexical on purpose: a line and the sentence that speaks it share at least one content word ("WHERE", "lọc"). It is a
check on the model's wording, never the source of a cue: cues come from the structure the writer asks for (BR-AIS-15).
"""

import re

from app.lesson_drafts.sentences import split_sentences


_WORD = re.compile(r"[\w']+", re.UNICODE)
# function words that carry no idea of their own, in the two lesson languages
_STOP = frozenset("""
và của là các những một có cho với trong để được không này đó thì khi ra vào theo từ đến như bạn ta chúng mình sẽ đã
đang cũng rất hơn nhất mỗi lại nên phải rồi còn về trên dưới sau hay hoặc nếu nhưng vì bởi do nó họ ai gì nào đây kia
thế vậy làm điều cái con người việc chỉ đều cả hãy nhé nhỉ ạ à
the a an of to is are was be for with at it its this that these those can will you we they he she do does what which
who how why then than into out up any each just also
""".split())
# SQL and code keywords (where, and, or, in, on, by, from, not, if, when) stay words: a code lesson's lines are made of them
_NUMBER = re.compile(r"\d{2,}")
_DATE = re.compile(r"\d{4}-\d{2}-\d{2}")
_NOW_WORDS = re.compile(r"\b(hôm nay|bây giờ|hiện tại|today|now|current date)\b", re.IGNORECASE)
_NOW_FUNCTIONS = re.compile(r"\b(now|curdate|current_date|current_timestamp|getdate|sysdate|today)\b", re.IGNORECASE)


def keywords(text: str) -> set[str]:
    """The content words of a text, case-folded; a word of one letter or a function word is not one."""
    return {w for w in (m.casefold() for m in _WORD.findall(text)) if len(w) > 1 and w not in _STOP}


def says(shown: str, said: str) -> bool:
    """A shown text and a spoken one share a content word; a shown text with none (a symbol, a number) always passes."""
    wanted = keywords(shown)
    return not wanted or bool(wanted & keywords(said))


def literal_problems(code: str, narration: str) -> list[str]:
    """Values the narration of a code scene gets wrong: a number the code does not hold, or a fixed date called today."""
    problems = []
    in_code = set(_NUMBER.findall(code))
    stray = sorted({n for n in _NUMBER.findall(narration) if n not in in_code and not any(n in c for c in in_code)})
    if stray:
        problems.append(f"The narration says {', '.join(stray[:3])}, which the code does not hold: say the values the "
                        "code shows, exactly")
    dates = _DATE.findall(code)
    if dates and _NOW_WORDS.search(narration) and not _NOW_FUNCTIONS.search(code):
        problems.append(f"The code compares with the fixed date {dates[0]}, but the narration calls it today: say "
                        "that date")
    return problems


def sentence_span(cues: list[int | None], at: int, sentences: int) -> range:
    """The sentences that speak line `at`: from its cue up to the next later cue, at most two when it is the last."""
    cue = cues[at]
    if cue is None:
        return range(0)
    later = [c for c in cues if c is not None and c > cue]
    return range(cue, min(later) if later else min(cue + 2, sentences))


def aligned(scene: dict) -> tuple[int, int]:
    """(lines whose cued sentences say them, cued lines) of a stored scene; the eval's alignment metric. A line counts
    when its own sentences share a word with it and no other sentence of the scene shares more: the line comes in
    on the sentence that speaks it, not merely on one that touches it."""
    cued, missed = _graded(scene)
    return cued - len(missed), cued


def missed(scene: dict) -> list[int]:
    """The indexes of the cued lines `aligned` does not count."""
    return _graded(scene)[1]


def _graded(scene: dict) -> tuple[int, list[int]]:
    lines, cues = scene.get("lines") or [], scene.get("cues")
    if scene.get("kind") == "title" or not lines or not cues or len(cues) != len(lines):
        return 0, []
    sentences = [keywords(s) for s in split_sentences(scene.get("narration") or "")]
    cued, misses = 0, []
    for at, line in enumerate(lines):
        if cues[at] is None:
            continue
        cued += 1
        wanted = keywords(line)
        if not wanted:
            continue
        scores = [len(wanted & said) for said in sentences]
        own = max((scores[i] for i in sentence_span(cues, at, len(sentences)) if i < len(scores)), default=0)
        if not (own > 0 and own >= max(scores, default=0)):
            misses.append(at)
    return cued, misses


def in_order(scene: dict) -> bool:
    """The lines come in as they are listed: no later line on an earlier sentence."""
    cues = [c for c in scene.get("cues") or [] if c is not None]
    return all(a <= b for a, b in zip(cues, cues[1:]))


def match_cues(lines: list[str], narration: str) -> list[int | None] | None:
    """Cues for narration written as one block (an edit that sends no beats): each line on the earliest sentence at or
    after the previous line's that shares the most words with it, or on its even share when none does. The fallback
    for re-attaching lines, never how the writer cues a scene."""
    if not lines:
        return None
    sentences = [keywords(s) for s in split_sentences(narration)]
    if not sentences:
        return [None] * len(lines)
    cues: list[int | None] = []
    floor = 0
    for at, line in enumerate(lines):
        wanted = keywords(line)
        scores = [len(wanted & sentences[j]) for j in range(floor, len(sentences))]
        best = max(scores) if scores else 0
        cue = floor + scores.index(best) if best else max(floor, at * len(sentences) // len(lines))
        cue = min(cue, len(sentences) - 1)
        cues.append(cue)
        floor = cue
    return cues
