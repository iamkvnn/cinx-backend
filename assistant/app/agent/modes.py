"""Tutor modes a learner picks with a chip: the rules the model is given, and the part of them code can check."""

import re
from enum import Enum

from app.agent.registry import Correction


class TutorMode(str, Enum):
    EXPLAIN = "EXPLAIN"
    GIVE_HINT = "GIVE_HINT"
    CHECK_UNDERSTANDING = "CHECK_UNDERSTANDING"


TUTOR_CAPABILITY = "learner.lesson_tutor"
# a check-understanding round asks this many questions, one a turn, then sums up
CHECK_QUESTIONS = 3

RULES = {
    TutorMode.EXPLAIN: (
        "Explain the point the learner asks about in plain words, citing the moment as [mm:ss] when the transcript "
        "has it, and give one short example. End with exactly one question that checks they understood."
    ),
    TutorMode.GIVE_HINT: (
        "Give only the next step, or point to the moment in the video that helps. Never give the full solution or the "
        "final answer, even if asked. End with exactly one question that asks the learner to try that step."
    ),
    TutorMode.CHECK_UNDERSTANDING: (
        "Check what the learner understood of this lesson with short questions, one per turn, each about a point the "
        "transcript makes and citing its moment as [mm:ss]. This is practice, never a grade."
    ),
}
MAX_WORDS = {TutorMode.EXPLAIN: 220, TutorMode.GIVE_HINT: 90, TutorMode.CHECK_UNDERSTANDING: 120}

_CODE = re.compile(r"```.*?```|`[^`\n]*`", re.DOTALL)
_WORD = re.compile(r"\w+")
_QUESTION = re.compile(r"[?？]+")


def instructions(mode: TutorMode, step: int) -> str:
    """The mode's rules for this turn; `step` counts the check-understanding turns just before it."""
    text = f"Mode the learner chose: {mode.value}. {RULES[mode]}"
    if mode is not TutorMode.CHECK_UNDERSTANDING:
        return text
    if step == 0:
        return f"{text} Ask the first of {CHECK_QUESTIONS} questions now."
    if step < CHECK_QUESTIONS:
        return (f"{text} The learner's message answers your previous question: say first whether it is right, explain "
                f"briefly citing the moment, then ask question {step + 1} of {CHECK_QUESTIONS}.")
    return (f"{text} The learner's message answers your last question: say whether it is right, then sum up what they "
            "got right and which moments to rewatch. Ask no new question.")


def check(answer: str, mode: TutorMode, step: int) -> Correction | None:
    """What code can hold the model to: a length and the number of questions. The answer stands after the last retry."""
    prose = _CODE.sub(" ", answer)
    words = len(_WORD.findall(prose))
    questions = question_count(answer)
    problems = []
    if words > MAX_WORDS[mode]:
        problems.append(f"it has {words} words, keep it under {MAX_WORDS[mode]}")
    if mode is TutorMode.CHECK_UNDERSTANDING and step == CHECK_QUESTIONS:
        if questions:
            problems.append("this turn sums up the round, so ask no new question")
    elif questions != 1 or not _ends_with_question(prose):
        problems.append(f"it must end with exactly one question (it has {questions})")
    if not problems:
        return None
    return Correction(f"Rewrite your answer for the {mode.value} mode: {'; '.join(problems)}.", fallback=answer)


def question_count(text: str) -> int:
    """Questions asked outside code: a `?` in a code sample is not one."""
    return len(_QUESTION.findall(_CODE.sub(" ", text)))


def step_of(previous_modes: list[str | None]) -> int:
    """Where this check-understanding turn falls in its round, from the session's earlier turns, newest first."""
    streak = 0
    for mode in previous_modes:
        if mode != TutorMode.CHECK_UNDERSTANDING.value:
            break
        streak += 1
    return streak % (CHECK_QUESTIONS + 1)


def _ends_with_question(text: str) -> bool:
    return text.rstrip().rstrip(")*_ \"'»”").endswith(("?", "？"))
