"""How the class is doing, from learning's aggregate endpoints only: no learner is named, ranked or singled out."""

import asyncio
from typing import Any

from pydantic_ai import FunctionToolset, RunContext

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.capabilities.instructor.common import call_learning, course_on_screen


async def learning_course_insights(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """Aggregates of the course on screen: lesson reach (drop-off), quiz results, engagement and Q&A activity."""
    course_id = course_on_screen(ctx)
    reach, quizzes, engagement, qna = await asyncio.gather(
        call_learning(ctx, "GET", f"/api/v1/learning/instructor/courses/{course_id}/lesson-reach"),
        call_learning(ctx, "GET", f"/api/v1/learning/instructor/courses/{course_id}/quizzes"),
        call_learning(ctx, "GET", f"/api/v1/learning/courses/{course_id}/engagement/overview"),
        call_learning(ctx, "GET", f"/api/v1/community/qna/statistics/courses/{course_id}"),
    )
    return {
        "courseId": course_id,
        "lessonReach": _lessons(reach),
        "quizzes": _quizzes(quizzes),
        "engagement": _only(engagement, ("activeLearnersInRange", "totalLearningSeconds", "averageProgressPercent",
                                          "completionRate")),
        "qna": _only(qna, ("questionsInRange", "answersInRange", "unansweredQuestionCount", "instructorAnswerRate")),
    }


def _lessons(body: Any) -> Any:
    if isinstance(body, dict) and "error" in body:
        return body
    rows = body if isinstance(body, list) else (body or {}).get("lessons") or []
    return [{"lessonId": r.get("lessonId"), "title": r.get("title"), "completedCount": r.get("completedCount"),
             "percent": r.get("percent"), "questionCount": r.get("questionCount")} for r in rows]


def _quizzes(body: Any) -> Any:
    if isinstance(body, dict) and "error" in body:
        return body
    rows = body if isinstance(body, list) else (body or {}).get("quizzes") or []
    keys = ("lessonId", "title", "questionCount", "attempts", "learnersAttempted", "averageScore", "passRate")
    return [{k: r.get(k) for k in keys} for r in rows]


def _only(body: Any, keys: tuple[str, ...]) -> Any:
    if not isinstance(body, dict) or "error" in body:
        return body
    return {k: body.get(k) for k in keys}


toolset = FunctionToolset([learning_course_insights], id="instructor.class_insights")

class_insights = registry.register(
    Capability(
        id="instructor.class_insights",
        persona=Persona.INSTRUCTOR,
        title="Understand how the class is doing",
        description="Explain lesson drop-off, quiz results, engagement and Q&A load of a course, from aggregates only.",
        instructions=(
            "Read the numbers with learning_course_insights and explain what stands out: where learners stop, which "
            "quiz is hard, whether Q&A waits. Use only aggregates; never name, rank or guess about individual learners. "
            "Suggest what the instructor might change and say it is a suggestion. If a figure is missing because of the "
            "instructor's role, say so."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value, Placement.INSTRUCTOR_STUDIO.value}),
    )
)
