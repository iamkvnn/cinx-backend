"""Citations in an answer, checked against what the tools returned in the conversation: video moments, file pages, policy links.

Only a citation that matches nothing returned is wrong; an answer without citations passes.
"""

import math
import re
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from typing import Any

from pydantic_ai.messages import ModelMessage

from app.agent.turns import returned as tool_returned
from app.agent.registry import Correction
from app.core.config import settings


TIME = "time"
PAGE = "page"
URL = "url"

# a moment a few seconds before a passage opens is the same sentence, rounded down
SLACK_S = 5
# the tail of the last cue in a window: its end is not returned, and a cue is a line or two
CUE_TAIL_S = 15
# a full passage carries no end mark; three times the duration of normal speech at TRANSCRIPT_PASSAGE_CHARS
PASSAGE_SPAN_S = 180
# the chunker closes a passage only when the next cue would overflow it, and a cue is shorter than this
LAST_PASSAGE_MARGIN = 200
MAX_LISTED = 12

_CLOCK = r"(?:\d+:)?\d{1,2}:\d{2}"
# "(Bài 2, [02:10])" as a whole, so stripping it leaves no empty parentheses; else a bare "[02:10]" (not arr[1:30])
_TIME_CITE = re.compile(rf"\((?:[^()\[\]]*?,\s*)?\[({_CLOCK})\]\)|(?<![\w\]])\[({_CLOCK})\]")
_MARK = re.compile(rf"\[({_CLOCK})\]")
_OPENING = re.compile(rf"^\s*\[({_CLOCK})\]")
_LOCATOR = r"p\.\s*\d+|page\s*\d+|trang\s*\d+|slide\s*\d+|§\s*\d+"
_PAGE_CITE = re.compile(rf"\(([^()]*?),\s*\[?({_LOCATOR})\]?\s*\)", re.IGNORECASE)
_EXCERPT_LOCATOR = re.compile(rf"\[({_LOCATOR})\]", re.IGNORECASE)
_URL_CITE = re.compile(r"\[([^\]]+)\]\((https?://[^)\s]+)\)|(https?://[^\s<>()\[\]]+)")


@dataclass(frozen=True)
class Citation:
    kind: str
    text: str
    start: int
    end: int
    # what is cited: (clock,), (file, locator) or (url,)
    ref: tuple[str, ...]
    # what stays in the answer when the citation is stripped: a link keeps its label
    keep: str = ""


_LESSON_NAME = re.compile(r"(?:bài|lesson)\s+(\d+(?:\.\d+)*)", re.IGNORECASE)
_THIS_LESSON = re.compile(r"bài (?:này|hiện tại|đang xem)|(?:this|current) (?:lesson|video)", re.IGNORECASE)


@dataclass
class _Returned:
    # (from, to, lessonId or None) of the transcript moments returned
    spans: list[tuple[int, float, str | None]] = field(default_factory=list)
    titles: dict[str, str] = field(default_factory=dict)
    # lessons read through the page's own transcript tool, not found by searching the course
    on_screen: set[str] = field(default_factory=set)
    marks: list[str] = field(default_factory=list)
    pages: dict[str, set[str]] = field(default_factory=dict)
    urls: set[str] = field(default_factory=set)


def checker(*kinds: str) -> Callable[[str, list[ModelMessage]], Correction | None]:
    """An answer_check for a capability whose answers cite the given kinds (TIME, PAGE, URL)."""
    wanted = frozenset(kinds)
    return lambda answer, messages: check(answer, messages, wanted)


def check(answer: str, messages: list[ModelMessage], kinds: frozenset[str]) -> Correction | None:
    """A correction naming the citations nothing in the conversation backs, with the answer stripped of them as fallback."""
    returned = _returned(messages)
    wrong = [c for c in citations(answer, kinds) if not _backed(c, returned, answer)]
    if not wrong:
        return None
    listed = ", ".join(dict.fromkeys(c.text for c in wrong))
    message = (f"These citations match nothing your tools returned for the lesson they are said about: {listed}. "
               f"{_what_was_returned(returned, {c.kind for c in wrong})} "
               "Correct them to what the results show, or remove them; keep the rest of the answer.")
    return Correction(message, strip(answer, wrong))


def citations(answer: str, kinds: frozenset[str]) -> Iterator[Citation]:
    if TIME in kinds:
        for m in _TIME_CITE.finditer(answer):
            yield Citation(TIME, m.group(0), m.start(), m.end(), (m.group(1) or m.group(2),))
    if PAGE in kinds:
        for m in _PAGE_CITE.finditer(answer):
            yield Citation(PAGE, m.group(0), m.start(), m.end(), (_name(m.group(1)), _locator(m.group(2))))
    if URL in kinds:
        for m in _URL_CITE.finditer(answer):
            if m.group(2):
                yield Citation(URL, m.group(0), m.start(), m.end(), (m.group(2),), keep=m.group(1))
            else:
                url = m.group(3).rstrip(".,;:!?'\"")
                yield Citation(URL, url, m.start(), m.start() + len(url), (url,))


def strip(answer: str, wrong: list[Citation]) -> str:
    out = answer
    for c in sorted(wrong, key=lambda c: c.start, reverse=True):
        before, after = out[:c.start], out[c.end:]
        if not c.keep:
            if before.endswith("(") and after.startswith(")"):
                before, after = before[:-1], after[1:]
            # one space goes with the citation, so "at [09:99]." does not become "at ."
            if before.endswith(" ") and (not after or after[0] in " \n.,;:!?)"):
                before = before[:-1]
        out = before + c.keep + after
    return out.strip()


def _backed(citation: Citation, returned: _Returned, answer: str) -> bool:
    if citation.kind == TIME:
        at = _seconds(citation.ref[0])
        lesson = _lesson_of(citation, returned, answer)
        return any(start - SLACK_S <= at <= end and (lesson is None or source in (None, lesson))
                   for start, end, source in returned.spans)
    if citation.kind == PAGE:
        name, locator = citation.ref
        return any(_same_file(name, file) and locator in locators for file, locators in returned.pages.items())
    return _url(citation.ref[0]) in returned.urls


def _lesson_of(citation: Citation, returned: _Returned, answer: str) -> str | None:
    """Which lesson a moment is said about: the one named before it (or later on its line), else the one on screen.
    None when the conversation holds one lesson only, or the name is not one the tools gave."""
    if len({source for _, _, source in returned.spans}) < 2:
        return None
    here = next(iter(returned.on_screen), None) if len(returned.on_screen) == 1 else None
    numbers = {m.group(1): lesson for lesson, title in returned.titles.items() if (m := _LESSON_NAME.search(title))}
    named = []
    for m in _LESSON_NAME.finditer(answer):
        named.append((m.start(), numbers.get(m.group(1))))
    for lesson, title in returned.titles.items():
        named += [(m.start(), lesson) for m in re.finditer(re.escape(title), answer, re.IGNORECASE)]
    named += [(m.start(), here) for m in _THIS_LESSON.finditer(answer)]
    named.sort(key=lambda found: found[0])
    before = [lesson for start, lesson in named if start < citation.start]
    if before:
        return before[-1]
    end = answer.find("\n", citation.end)
    after = [lesson for start, lesson in named if citation.end <= start < (end if end >= 0 else len(answer))]
    return after[0] if after else here


def _returned(messages: list[ModelMessage]) -> _Returned:
    returned = _Returned()
    for message in messages:
        for part in message.parts:
            if tool_returned(part):
                _collect(part.content, returned)
    return returned


def _collect(value: Any, returned: _Returned) -> None:
    """Walks a tool result for the shapes the tools return: cues with "at", excerpts, material files and urls."""
    if isinstance(value, list):
        for item in value:
            _collect(item, returned)
        return
    if not isinstance(value, dict):
        return
    lesson = value.get("lessonId") if isinstance(value.get("lessonId"), str) else None
    title = value.get("lessonTitle") if isinstance(value.get("lessonTitle"), str) else None
    if lesson and title:
        returned.titles[lesson] = title
    cues = [c.get("at") for c in value.get("cues") or [] if isinstance(c, dict) and isinstance(c.get("at"), str)]
    cues = [at for at in cues if re.fullmatch(_CLOCK, at)]
    if cues:
        # a window is consecutive cues, so every moment from its first to its last was returned
        returned.spans.append((_seconds(cues[0]), _seconds(cues[-1]) + CUE_TAIL_S, lesson))
        if lesson:
            returned.on_screen.add(lesson)
        returned.marks.append(f"[{cues[0]}]–[{cues[-1]}]")
    excerpt = value.get("excerpt")
    if isinstance(excerpt, str) and (opening := _OPENING.match(excerpt)):
        start = _seconds(opening.group(1))
        body = excerpt[opening.end():].strip()
        # a passage well short of the limit is the last of its video and runs to the end
        last = not value.get("_shortened") and len(body) < settings.TRANSCRIPT_PASSAGE_CHARS - LAST_PASSAGE_MARGIN
        # sparse speech can put a passage's later marks past the span a passage usually covers
        marked = max([_seconds(mark) for mark in _MARK.findall(body)], default=start) + CUE_TAIL_S
        returned.spans.append((start, math.inf if last else max(start + PASSAGE_SPAN_S, marked), lesson))
        returned.marks.append(f"[{opening.group(1)}]" + (" onwards" if last else "") + (f" of {title}" if title else ""))
    if isinstance(excerpt, str) and isinstance(value.get("file"), str):
        found = {_locator(locator) for locator in _EXCERPT_LOCATOR.findall(excerpt)}
        returned.pages.setdefault(_name(value["file"]), set()).update(found)
    url = value.get("url")
    if isinstance(url, str) and url.startswith(("http://", "https://")):
        returned.urls.add(_url(url))
    for item in value.values():
        if isinstance(item, (dict, list)):
            _collect(item, returned)


def _what_was_returned(returned: _Returned, kinds: set[str]) -> str:
    parts = []
    if TIME in kinds:
        parts.append(f"Transcript moments returned: {', '.join(returned.marks[:MAX_LISTED])}." if returned.marks
                     else "No transcript was returned in this turn, so no moment can be cited.")
    if PAGE in kinds:
        pages = [f"{file} {', '.join(sorted(locators))}" for file, locators in returned.pages.items() if locators]
        parts.append(f"File pages returned: {'; '.join(pages[:MAX_LISTED])}." if pages
                     else "No file page was returned in this turn, so none can be cited.")
    if URL in kinds:
        parts.append(f"Links returned: {', '.join(sorted(returned.urls)[:MAX_LISTED])}." if returned.urls
                     else "No link was returned in this turn, so none can be cited.")
    return " ".join(parts)


def _seconds(clock: str) -> int:
    hours, minutes, seconds = ([0] + [int(part) for part in clock.split(":")])[-3:]
    return (hours * 60 + minutes) * 60 + seconds


def _locator(text: str) -> str:
    locator = re.sub(r"\s+", "", text.casefold())
    return re.sub(r"^(?:page|trang)", "p.", locator)


def _name(text: str) -> str:
    return " ".join(text.casefold().split())


def _same_file(cited: str, file: str) -> bool:
    stem = file.rsplit(".", 1)[0] if "." in file else file
    return cited in (file, stem) or (len(cited) >= 3 and cited in file)


def _url(url: str) -> str:
    return url.rstrip("/")
