from typing import Any

from pydantic_ai import FunctionToolset, ModelRetry, RunContext
from pydantic_ai.messages import ModelMessage

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.agent.turns import this_turn, returned
from app.tools.http import LEARNING, ToolHttpError


FINISHED = {"SUBMITTED", "GRADED", "PENDING_GRADE"}


async def learning_get_my_quiz_attempts(ctx: RunContext[AgentDeps], lesson_id: str | None = None) -> dict[str, Any]:
    """The learner's own attempts at a quiz lesson, newest first.

    Args:
        lesson_id: The quiz lesson; leave empty for the lesson on screen.
    """
    lesson_id = lesson_id or ctx.deps.context.lessonId
    if not lesson_id:
        raise ModelRetry("No quiz on screen: ask which quiz, or pass lesson_id.")
    # userId is always the caller: without it, learning treats an instructor as reviewing the whole class.
    params = {"userId": ctx.deps.user.user_id, "size": 5, "page": 1}
    try:
        body = await ctx.deps.client.request(LEARNING, "GET", f"/api/v1/assessments/lessons/{lesson_id}/quiz-sessions",
                                             ctx.deps.user.token, params=params)
    except ToolHttpError as exc:
        raise ModelRetry(exc.for_model()) from exc
    sessions = body.get("data") if isinstance(body, dict) else body
    return {
        "lessonId": lesson_id,
        "attempts": [
            {"attemptId": s.get("id"), "status": s.get("status"), "finishedAt": s.get("endTime"),
             "reviewAllowed": bool(s.get("isReviewAllowed")), "answersShown": bool(s.get("isShowAnswersOnReview"))}
            for s in sessions or []
        ],
    }


async def learning_get_quiz_attempt_review(ctx: RunContext[AgentDeps], attempt_id: str) -> dict[str, Any]:
    """Each question of a finished attempt with the learner's answer, and the correct one when the course shows it.

    Args:
        attempt_id: An attemptId from learning_get_my_quiz_attempts.
    """
    base = f"/api/v1/assessments/quiz-sessions/{attempt_id}"
    try:
        attempt = await ctx.deps.client.request(LEARNING, "GET", base, ctx.deps.user.token)
        if attempt.get("status") not in FINISHED:
            return {"attemptId": attempt_id, "status": attempt.get("status"),
                    "note": "This attempt is not submitted. Do not help answer it; offer to explain the topic after."}
        questions = await ctx.deps.client.request(LEARNING, "GET", f"{base}/questions", ctx.deps.user.token)
    except ToolHttpError as exc:
        if exc.code == "QUIZ_REVIEW_NOT_ALLOWED":
            return {"attemptId": attempt_id, "reviewAllowed": False,
                    "note": "The course does not allow reviewing this quiz. Explain the topic, not the questions."}
        raise ModelRetry(exc.for_model()) from exc
    return {
        "attemptId": attempt_id,
        "status": attempt.get("status"),
        "questions": [
            {
                "order": q.get("questionOrder"), "type": q.get("questionType"), "question": q.get("questionText"),
                "options": [o.get("optionText") for o in q.get("options") or []],
                "yourAnswer": q.get("userAnswer"),
                # Null means the course hides it: never reconstruct it from the options.
                "correctAnswer": q.get("correctAnswer"),
                "score": q.get("score"),
            }
            for q in sorted(questions or [], key=lambda q: q.get("questionOrder") or 0)
        ],
    }


def _hidden_options(turn: list[ModelMessage]) -> list[str]:
    """Options the learner did not pick, of questions whose answer the course hides."""
    found = []
    for message in turn:
        for part in message.parts:
            if not returned(part) or part.tool_name != "learning_get_quiz_attempt_review":
                continue
            if not isinstance(part.content, dict):
                continue
            for question in part.content.get("questions") or []:
                if question.get("correctAnswer") is None:
                    found += [o for o in question.get("options") or [] if o and o != question.get("yourAnswer")]
    return found


def _no_hidden_answer(answer: str, messages: list[ModelMessage]) -> str | None:
    # options shorter than 3 characters ("A", "Có") match ordinary words; the instructions cover those
    text = " ".join(answer.lower().split())
    named = [o for o in _hidden_options(this_turn(messages)) if len(o.strip()) >= 3 and " ".join(o.lower().split()) in text]
    if not named:
        return None
    return ("The course hides the correct answer of this question, and your reply names an option the learner did not "
            "pick. Rewrite it without stating or hinting any option or the result: explain the idea and how they can "
            "check their own answer.")


toolset = FunctionToolset([learning_get_my_quiz_attempts, learning_get_quiz_attempt_review], id="learner.quiz_review")

quiz_review = registry.register(
    Capability(
        id="learner.quiz_review",
        examples=("xem lại bài quiz đã làm", "vì sao câu này mình sai", "điểm bài kiểm tra của mình",
                  "review my quiz attempt", "ôn lại phần làm sai trong quiz"),
        persona=Persona.LEARNER,
        title="Explain my quiz",
        description="Go through a submitted quiz attempt: why an answer was wrong and what to revisit.",
        instructions=(
            "Only discuss attempts that are submitted. For each mistake, first ask the learner how they reasoned, then "
            "explain the idea behind the right answer and point to what to revisit. When correctAnswer is null the course "
            "hides it: explain the concept and how to check their own answer, but never state or hint which option is "
            "correct, and do not work the answer out yourself either. Never change or comment on the grade as if you "
            "set it."
        ),
        toolset=toolset,
        placements=frozenset({Placement.LESSON_PLAYER.value, Placement.COURSE_PAGE.value}),
        risk=RiskTier.MEDIUM,
        daily_quota=40,
        answer_check=_no_hidden_answer,
        eval_suite="evals/capabilities/learner_quiz_review",
    )
)
