"""Narration split into sentences exactly as the render worker splits it, because a cue is an index into this split.

Mirrors render/src/tts/sentences.ts: whitespace collapsed, ICU sentence boundaries (UAX #29), and a piece with no
letter or digit ("...") joined to the sentence before it. `contracts/lesson-style/sentences.fixture.json` is the shared test.
"""

import re
import unicodedata


# JavaScript's \s and String.trim(), which Python's \s does not match exactly
_JS_SPACE = re.compile("[\\t\\n\\v\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+")
_JS_EDGE = "\t\n\v\f\r                " \
           "  　﻿"

_ATERM = frozenset(".․﹒．")
# Sentence_Terminal minus ATerm (ellipsis U+2026 is not one)
_STERM = frozenset("!?։؝؞؟۔܀܁܂߹।॥၊။።፧፨"
                   "᙮᠃᠉‼‽⁇⁈⁉⸮⸼。﹖﹗！？｡")
_SCONTINUE = frozenset(",-:;՝،؍߸᠂᠈–—、︐︑︓︱︲﹐"
                       "﹑﹕﹘﹣ﹽ，－：；､")
_QUOTES = frozenset("\"'«»‘’‚‛“”„‟‹›")


def _cls(ch: str) -> str:
    """The sentence-break class of one character; Extend and Format are folded into the character before."""
    if ch in _ATERM:
        return "ATerm"
    if ch in _STERM:
        return "STerm"
    if ch in _SCONTINUE:
        return "SContinue"
    category = unicodedata.category(ch)
    if category in ("Mn", "Me", "Mc") or ch in "‌‍":
        return "Extend"
    if category == "Cf":
        return "Format"
    if ch in "\u0085  ":
        return "Sep"
    if ch in "\r\n":
        return "CR" if ch == "\r" else "LF"
    if ch.isspace() or category == "Zs":
        return "Sp"
    if category == "Ll":
        return "Lower"
    if category in ("Lu", "Lt"):
        return "Upper"
    if category in ("Lo", "Lm", "Nl"):
        return "OLetter"
    if category == "Nd":
        return "Numeric"
    if category in ("Ps", "Pe", "Pi", "Pf") or ch in _QUOTES:
        return "Close"
    return "Other"


def _boundaries(text: str) -> list[int]:
    """Character offsets where a new sentence starts (UAX #29 SB3 to SB11; the text holds no line breaks)."""
    chars: list[tuple[int, str]] = []
    for offset, ch in enumerate(text):
        kind = _cls(ch)
        if kind in ("Extend", "Format") and chars:
            continue
        chars.append((offset, "Other" if kind in ("Extend", "Format") else kind))
    kinds = [k for _, k in chars]
    cuts: list[int] = []
    for k in range(1, len(kinds)):
        before, after = kinds[k - 1], kinds[k]
        if before == "CR" and after == "LF":
            continue
        if before in ("Sep", "CR", "LF"):
            cuts.append(chars[k][0])
            continue
        # the sentence terminator that this position follows: ATerm|STerm, Close*, Sp*
        j = k - 1
        while j >= 0 and kinds[j] == "Sp":
            j -= 1
        spaced = j < k - 1
        while j >= 0 and kinds[j] == "Close":
            j -= 1
        term = kinds[j] if j >= 0 and kinds[j] in ("ATerm", "STerm") else None
        if before == "ATerm" and after == "Numeric":
            continue
        if before == "ATerm" and k >= 2 and kinds[k - 2] in ("Upper", "Lower") and after == "Upper":
            continue
        if term == "ATerm":
            n = k
            while n < len(kinds) and kinds[n] not in ("OLetter", "Upper", "Lower", "Sep", "CR", "LF", "ATerm", "STerm"):
                n += 1
            if n < len(kinds) and kinds[n] == "Lower":
                continue
        if term and after in ("SContinue", "ATerm", "STerm"):
            continue
        if term and not spaced and after in ("Close", "Sp", "Sep", "CR", "LF"):
            continue
        if term and spaced and after in ("Sp", "Sep", "CR", "LF"):
            continue
        if term:
            cuts.append(chars[k][0])
    return cuts


def split_sentences(narration: str) -> list[str]:
    """The sentences spoken one by one, in order; empty narration has none."""
    text = _JS_SPACE.sub(" ", narration).strip(_JS_EDGE)
    if not text:
        return []
    starts = [0, *_boundaries(text), len(text)]
    out: list[str] = []
    for a, b in zip(starts, starts[1:]):
        piece = text[a:b].strip(_JS_EDGE)
        if not piece:
            continue
        if out and not any(unicodedata.category(c)[0] in "LN" for c in piece):
            out[-1] += f" {piece}"
        else:
            out.append(piece)
    return out
