"""Literal repeats among a quiz's questions: folded content words and their bigrams, compared by Jaccard.

Meaning is not compared, so two wordings of one idea both pass; the writer's prompt lists the quiz's questions to
catch most of those before this check runs.
"""

import re
from collections.abc import Sequence

from app.core.config import settings
from app.knowledge.hybrid import STOPWORDS, fold, tokenize, words


# Openers most choice questions share; left in, two questions on unrelated points would match on them alone.
_OPENER_PHRASES = sorted((fold(phrase) for phrase in (
    "điều nào sau đây", "câu nào sau đây", "phát biểu nào sau đây", "nhận định nào sau đây", "lựa chọn nào sau đây",
    "phương án nào", "đáp án nào", "đúng về", "sai về", "nói về", "đúng nhất", "là đúng", "là sai", "mô tả đúng",
    "which of the following", "which statement", "which option", "is true", "is false", "is correct", "best describes",
    "true about", "false about",
)), key=len, reverse=True)
_OPENERS = re.compile(r"\b(?:" + "|".join(re.escape(phrase) for phrase in _OPENER_PHRASES) + r")\b")
_STOP = STOPWORDS | {"following", "true", "false", "correct", "incorrect", "statement", "statements", "best", "describes"}


def _stripped(text: str | None) -> str:
    return _OPENERS.sub(" ", fold(text))


def normalize(text: str | None) -> str:
    """Without marks, case, stopwords or the usual opener: two questions equal here ask the same thing."""
    return " ".join(word for word in words(_stripped(text)) if word not in _STOP)


def terms(text: str | None) -> set[str]:
    """Content words, plus bigrams of two content words side by side."""
    return {term for term in tokenize(_stripped(text)) if not any(part in _STOP for part in term.split("_"))}


def similarity(first: str | None, second: str | None) -> float:
    """1.0 when both normalize to the same text, else the Jaccard index of their terms."""
    left, right = normalize(first), normalize(second)
    if not left or not right:
        return 0.0
    if left == right:
        return 1.0
    a, b = terms(first), terms(second)
    return len(a & b) / len(a | b)


def closest(text: str | None, candidates: Sequence[str], threshold: float | None = None) -> str | None:
    """The candidate `text` most likely repeats, or None when none reaches the threshold."""
    floor = settings.PRACTICE_DUPLICATE_JACCARD if threshold is None else threshold
    best, best_score = None, 0.0
    for candidate in candidates:
        score = similarity(text, candidate)
        if score > best_score:
            best, best_score = candidate, score
    return best if best is not None and best_score >= floor else None


def nearest(excerpt: str, candidates: Sequence[str], limit: int) -> list[str]:
    """Up to `limit` candidates sharing the most terms with the excerpt; ties keep their order."""
    wanted = terms(excerpt)
    ranked = sorted(range(len(candidates)), key=lambda i: -len(terms(candidates[i]) & wanted))
    return [candidates[i] for i in ranked[:limit]]
