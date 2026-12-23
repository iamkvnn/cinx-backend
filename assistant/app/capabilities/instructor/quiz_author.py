"""A quiz asked for in chat: drafted from the course, written to learning only once the instructor approves it."""

from typing import Any, Literal

from pydantic import AliasChoices, BaseModel, Field, field_validator, model_validator
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.instructor.common import (
    course_on_screen,
    editor_course,
    editor_curriculum,
    learning_get_draft_curriculum,
    materials_search,
)
from app.capabilities.instructor.course_author import _cannot_edit
from app.capabilities.instructor.lesson_content import learning_read_lesson
from app.tools.course import editable_or_published
from app.tools.http import LEARNING, ServiceClient, ToolHttpError

QUIZ_WRITE = "quiz.write"

MAX_QUESTIONS = 20
MAX_OPTIONS = 10
# every row of these is part of the answer: none is a wrong option
ALL_ROWS_RIGHT = ("SHORT_TEXT", "MATCHING", "ORDERING")


def _plain(text: str | None) -> str:
    return " ".join((text or "").casefold().split())


class QuizOption(BaseModel):
    optionText: str = Field(min_length=1, max_length=2000, validation_alias=AliasChoices("optionText", "text"))
    isCorrect: bool = True
    # set from the position in the list, which is the right order of an ordering question
    optionOrder: int | None = None
    matchText: str | None = Field(default=None, max_length=2000, description="MATCHING only: the right side of the pair.")

    @field_validator("optionText", "matchText", mode="before")
    @classmethod
    def _trim(cls, value):
        return value.strip() if isinstance(value, str) else value


class QuizQuestion(BaseModel):
    """learning's CreateQuizQuestionRequest, with the answer key rules the web editor enforces and learning does not."""

    questionText: str = Field(min_length=1, max_length=2000)
    questionType: Literal["SINGLE_CHOICE", "MULTI_CHOICE", "SHORT_TEXT", "MATCHING", "ORDERING"]
    scoringMethod: Literal["ALL_OR_NOTHING", "PARTIAL_CREDIT", "NEGATIVE_MARK"] = "ALL_OR_NOTHING"
    options: list[QuizOption] = Field(
        min_length=1, max_length=MAX_OPTIONS,
        description="Choice: the answers, isCorrect marking the key. SHORT_TEXT: every accepted answer. ORDERING: the "
                    "items in the right order. MATCHING: one pair each, optionText with its matchText.")
    explanation: str | None = Field(default=None, max_length=2000, description="Why the answer is right.")
    aiAssisted: bool = True

    @field_validator("questionText", "explanation", mode="before")
    @classmethod
    def _trim(cls, value):
        return value.strip() if isinstance(value, str) else value

    def _check_options(self) -> None:
        """Refuses options that cannot make a fair question of this kind."""
        kind = self.questionType
        if kind != "SHORT_TEXT" and len(self.options) < 2:
            raise ValueError(f"A {kind} question needs at least two options.")
        texts = [_plain(o.optionText) for o in self.options]
        if len(set(texts)) != len(texts):
            raise ValueError("The options of a question must differ from each other.")
        correct = sum(o.isCorrect for o in self.options)
        if kind == "SINGLE_CHOICE" and correct != 1:
            raise ValueError("A single choice question has exactly one right answer.")
        if kind == "MULTI_CHOICE" and correct == 0:
            raise ValueError("A multiple choice question has at least one right answer.")
        if kind == "MATCHING":
            matches = [_plain(o.matchText) for o in self.options]
            if not all(matches) or len(set(matches)) != len(matches):
                raise ValueError("Every option of a matching question needs its own matchText.")

    @model_validator(mode="after")
    def _key(self):
        self._check_options()
        kind = self.questionType
        for position, option in enumerate(self.options):
            option.optionOrder = position + 1
            option.isCorrect = True if kind in ALL_ROWS_RIGHT else option.isCorrect
            option.matchText = option.matchText if kind == "MATCHING" else None
        if kind == "SHORT_TEXT":
            self.scoringMethod = "ALL_OR_NOTHING"
        self.aiAssisted = True
        return self


def _signature(kind: str | None, text: str | None, options: list[str | None]) -> tuple:
    # generic stems repeat ("Which is true?"), so the options tell two questions apart
    return kind, _plain(text), tuple(sorted(_plain(o) for o in options))


def _drafted(question: QuizQuestion) -> tuple:
    return _signature(question.questionType, question.questionText, [o.optionText for o in question.options])


def _stored(question: dict[str, Any]) -> tuple:
    return _signature(question.get("questionType"), question.get("questionText"),
                      [o.get("optionText") for o in question.get("options") or []])


class QuizWrite(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    # an existing quiz lesson, or None for a new one titled lessonTitle in sectionId
    lessonId: str | None = Field(default=None, min_length=1, max_length=64)
    sectionId: str | None = Field(default=None, min_length=1, max_length=64)
    lessonTitle: str = Field(default="", max_length=200)
    questions: list[QuizQuestion] = Field(min_length=1, max_length=MAX_QUESTIONS)

    @model_validator(mode="after")
    def _target(self):
        if self.lessonId is None and not (self.sectionId and self.lessonTitle.strip()):
            raise ValueError("A new quiz lesson needs sectionId and lessonTitle.")
        if len({_drafted(q) for q in self.questions}) != len(self.questions):
            raise ValueError("The same question is listed twice.")
        return self


def _quiz_path(course_id: str, lesson_id: str) -> str:
    return f"/api/v1/courses/{course_id}/lessons/{lesson_id}/quizzes"


async def _existing(client: ServiceClient, token: str, course_id: str, lesson_id: str) -> list[dict[str, Any]] | None:
    """The quiz's questions, or None when the lesson has no quiz yet."""
    try:
        return await client.request(LEARNING, "GET", f"{_quiz_path(course_id, lesson_id)}/questions", token) or []
    except ToolHttpError as exc:
        if exc.status != 404:
            raise
    return None


def _named_quiz(ctx: RunContext[AgentDeps], lessons: dict, lesson_id: str, section: str) -> str:
    """The quiz lesson meant: the named one, else the open one when no chapter for a new one was given."""
    chosen = lesson_id.strip()
    if chosen or section:
        return chosen
    on_screen = (ctx.deps.context.lessonId or "").strip()
    if (lessons.get(on_screen) or {}).get("lessonType") != "QUIZ":
        raise ModelRetry("No quiz lesson is named or open: give section_id and lesson_title for a new one, asking "
                         "the instructor which chapter if they have not said.")
    return on_screen


async def _add_to_quiz(ctx: RunContext[AgentDeps], course_id: str, lessons: dict, chosen: str,
                       questions: list[QuizQuestion]) -> dict[str, Any]:
    """The card's target for questions added to a quiz, none of which it asks already."""
    lesson = lessons.get(chosen)
    if lesson is None or lesson.get("lessonType") != "QUIZ":
        raise ModelRetry("That is not a quiz lesson of this course.")
    try:
        asked = await _existing(ctx.deps.client, ctx.deps.user.token, course_id, chosen)
    except ToolHttpError as exc:
        return {"error": exc.for_model()}
    there = {_stored(q) for q in asked or []}
    repeated = [q.questionText for q in questions if _drafted(q) in there]
    if repeated:
        raise ModelRetry(f"The quiz already asks: {'; '.join(repeated[:5])}. Replace these with other questions.")
    return {"lessonId": chosen, "sectionId": None, "lessonTitle": (lesson.get("title") or "")[:200]}


def _new_quiz(sections: list, section: str, lesson_title: str) -> dict[str, Any]:
    if section not in {s.get("id") for s in sections}:
        raise ModelRetry("No chapter with that id: read the curriculum.")
    if not lesson_title.strip():
        raise ModelRetry("Give lesson_title for the new quiz lesson.")
    return {"lessonId": None, "sectionId": section, "lessonTitle": lesson_title.strip()[:200]}


async def quiz_propose(ctx: RunContext[AgentDeps], questions: list[QuizQuestion], lesson_id: str = "",
                       section_id: str = "", lesson_title: str = "") -> dict[str, Any]:
    """Propose the questions of one quiz. Nothing is created or added until the instructor approves the card.

    Args:
        questions: One to twenty scored questions.
        lesson_id: An existing quiz lesson to add to; leave empty for the quiz lesson open in the editor.
        section_id: The chapter for a new quiz lesson, only when no existing quiz lesson is meant.
        lesson_title: The title of that new quiz lesson.
    """
    course_id = course_on_screen(ctx)
    if not 1 <= len(questions) <= MAX_QUESTIONS:
        raise ModelRetry(f"Give one to {MAX_QUESTIONS} questions.")
    if len({_drafted(q) for q in questions}) != len(questions):
        raise ModelRetry("The same question is listed twice.")
    draft = await editor_course(ctx, course_id)
    refused = draft if "error" in draft else _cannot_edit(draft)
    if refused:
        return refused
    curriculum = await editor_curriculum(ctx, course_id)
    if "error" in curriculum:
        return curriculum
    sections = curriculum.get("sections") or []
    lessons = {l.get("id"): l for s in sections for l in s.get("lessons") or []}
    section = section_id.strip()
    chosen = _named_quiz(ctx, lessons, lesson_id, section)
    target = (await _add_to_quiz(ctx, course_id, lessons, chosen, questions) if chosen
              else _new_quiz(sections, section, lesson_title))
    if "error" in target:
        return target
    return await ctx.deps.propose(QUIZ_WRITE, {
        "courseId": course_id, **target, "questions": [q.model_dump() for q in questions]})


async def _leftover(payload: QuizWrite, token: str, client: ServiceClient) -> str | None:
    """A quiz lesson an earlier, interrupted write of this quiz created: same chapter and title, nothing else asked."""
    curriculum = await editable_or_published(client, token, payload.courseId, "/curriculum")
    wanted = {_drafted(q) for q in payload.questions}
    same = [lesson for section in curriculum.get("sections") or [] if section.get("id") == payload.sectionId
            for lesson in section.get("lessons") or []
            if lesson.get("lessonType") == "QUIZ" and _plain(lesson.get("title")) == _plain(payload.lessonTitle)]
    for lesson in same:
        asked = await _existing(client, token, payload.courseId, lesson["id"])
        if all(_stored(q) in wanted for q in asked or []):
            return lesson["id"]
    return None


async def _write(payload: QuizWrite, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    """The lesson when new, then the quiz with its questions; what is already there is never written again."""
    lesson_id, created = payload.lessonId, False
    if lesson_id is None:
        lesson_id = await _leftover(payload, token, client)
    if lesson_id is None:
        made = await client.request(
            LEARNING, "POST", f"/api/v1/courses/{payload.courseId}/sections/{payload.sectionId}/lessons", token,
            json={"title": payload.lessonTitle.strip(), "duration": 0, "lessonType": "QUIZ", "isPreview": False,
                  "prerequisiteIds": [], "aiAssisted": True},
            idempotency_key=f"{idempotency_key}:lesson")
        lesson_id, created = made["id"], True
    path = _quiz_path(payload.courseId, lesson_id)
    bodies = [q.model_dump(mode="json") for q in payload.questions]
    asked = await _existing(client, token, payload.courseId, lesson_id)
    if asked is None:
        try:
            # the settings the web editor starts a quiz with, asking every question
            await client.request(LEARNING, "POST", path, token, json={
                "numberOfQuestionPerQuizSession": len(bodies), "maxAttempt": None, "duration": None,
                "isReviewAllowed": True, "isShowAnswersOnReview": True, "shuffleQuestions": False,
                "shuffleOptions": False, "scoringMode": "HIGHEST", "questions": bodies})
            return _written(payload, lesson_id, len(bodies), 0, created)
        except ToolHttpError as exc:
            if exc.status != 409:
                raise
            asked = await _existing(client, token, payload.courseId, lesson_id)
    there = {_stored(q) for q in asked or []}
    added = 0
    for i, (question, body) in enumerate(zip(payload.questions, bodies)):
        if _drafted(question) in there:
            continue
        await client.request(LEARNING, "POST", f"{path}/questions", token, json=body,
                             idempotency_key=f"{idempotency_key}:q{i}")
        added += 1
    return _written(payload, lesson_id, added, len(bodies) - added, created)


def _written(payload: QuizWrite, lesson_id: str, added: int, skipped: int, created: bool) -> dict[str, Any]:
    return {"courseId": payload.courseId, "lessonId": lesson_id, "lessonTitle": payload.lessonTitle,
            "added": added, "skipped": skipped, "createdLesson": created}


action_types.register(ActionType(
    id=QUIZ_WRITE, target_service="learning", payload_model=QuizWrite, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"lessonTitle": p.lessonTitle, "newLesson": p.lessonId is None,
                       "questionCount": len(p.questions), "questions": [q.model_dump() for q in p.questions]},
    execute=_write, supersede_group="quiz_write",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated", [result["lessonId"]])],
))


toolset = FunctionToolset([learning_get_draft_curriculum, learning_read_lesson, materials_search, quiz_propose],
                          id="instructor.quiz_author")

quiz_author = registry.register(
    Capability(
        id="instructor.quiz_author",
        eval_suite="evals/capabilities/instructor_quiz_author",
        persona=Persona.INSTRUCTOR,
        title="Write a quiz",
        description="Write the questions of a quiz lesson (single choice, multiple choice, matching, ordering, short "
                    "answer), into an existing quiz or a new quiz lesson in a chapter. Not for questions that pop up "
                    "while a video plays.",
        instructions=(
            "One quiz per request. If the instructor has not said how many questions they want, ask how many (suggest "
            "a number) and stop there. Read the curriculum to find the target: the quiz lesson open or named, otherwise "
            "a new quiz lesson in the chapter they name; ask which chapter when neither is clear. Ground the questions "
            "on the course: search materials_search, and read the lessons the quiz covers with learning_read_lesson, "
            "including the target quiz so you repeat none of its questions. If there are no relevant materials or "
            "lesson content, write from the instructor's description and say so; otherwise name the files and lessons "
            "used. Write in the course's language. Use the question types asked for, else mostly single choice. Only "
            "scored types: no essay. Wrong options are plausible mistakes. Each question gets a short explanation. "
            "Then call quiz_propose; the card is where the instructor edits and approves, so do not repeat the "
            "questions in your answer and never say they were saved before that. Answer in the instructor's language."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({QUIZ_WRITE}),
        risk=RiskTier.MEDIUM,
    )
)
