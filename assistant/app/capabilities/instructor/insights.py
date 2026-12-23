"""How the class is doing, from learning's aggregate endpoints only: no learner is named, ranked or singled out."""

import asyncio
from datetime import timedelta
from typing import Any

from pydantic_ai import FunctionToolset, RunContext, Tool
from pydantic_ai.tools import ToolDefinition

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.capabilities.instructor.common import call_commerce, call_learning, course_on_screen
from app.core.business_time import business_today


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


async def instructor_dashboard_numbers(ctx: RunContext[AgentDeps], days: int = 30) -> dict[str, Any]:
    """The numbers the instructor's dashboard shows for the last `days` days (1 to 365; the dashboard's default is 30): new
    learners now and before, total learners, rating, reviews waiting for a reply, work waiting and overdue, certificate
    requests waiting, revenue (gross, platform fee, what the instructor receives) and one row per course. With a course
    on screen the figures are that course's."""
    days = max(1, min(days, 365))
    end = business_today()
    start = end - timedelta(days=days - 1)
    course_id = ctx.deps.context.courseId
    window = {"from": start.isoformat(), "to": end.isoformat(), "courseId": course_id}
    overview, inbox, revenue = await asyncio.gather(
        call_learning(ctx, "GET", "/api/v1/learning/instructor/overview", params=window),
        call_learning(ctx, "GET", "/api/v1/learning/instructor/inbox/summary"),
        call_commerce(ctx, "GET", "/api/v1/orders/instructor/revenue", params={**window, "groupBy": "DAY"}),
    )
    return {
        "range": {"from": window["from"], "to": window["to"], "days": days, "courseId": course_id},
        "overview": _only(overview, ("newLearners", "newLearnersPrevious", "totalLearners", "rating", "ratingPrevious", "reviews",
                                     "unrepliedReviews", "waiting", "overdue", "courses")),
        "inbox": _only(inbox, ("waiting", "overdue", "pendingCertificates", "courses")),
        "revenue": _only(revenue, ("gross", "fee", "feePercent", "net", "previousGross", "orders", "byCourse")),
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


async def _course_open(ctx: RunContext[AgentDeps], definition: ToolDefinition) -> ToolDefinition | None:
    # without a course the call can only be turned down
    return definition if ctx.deps.context.courseId else None


toolset = FunctionToolset([Tool(learning_course_insights, prepare=_course_open), instructor_dashboard_numbers],
                          id="instructor.class_insights")

class_insights = registry.register(
    Capability(
        id="instructor.class_insights",
        persona=Persona.INSTRUCTOR,
        title="Understand how the class is doing",
        description="Explain lesson drop-off, quiz results, engagement and Q&A load of a course, and answer with the dashboard numbers: new learners, rating, revenue, work waiting or overdue, certificate requests. Aggregates only.",
        instructions=(
            "For the instructor's own numbers (new learners, rating, revenue, work waiting or overdue, certificate requests) "
            "call instructor_dashboard_numbers: they are the figures on the dashboard; quote them as they are and never "
            "estimate. With a course open, read the class with learning_course_insights; without one, say that opening a "
            "course shows where its learners stop. Explain what stands out: where learners stop, which "
            "quiz is hard, whether Q&A waits. Use only aggregates; never name, rank or guess about individual learners. "
            "Suggest what the instructor might change and say it is a suggestion. If a figure is missing because of the "
            "instructor's role, say so."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value, Placement.INSTRUCTOR_STUDIO.value}),
    )
)
