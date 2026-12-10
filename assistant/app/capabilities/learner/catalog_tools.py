"""Read tools over the learning catalog, shared by the learner capabilities."""

from typing import Any

from pydantic_ai import ModelRetry, RunContext

from app.agent.deps import AgentDeps
from app.core.config import settings
from app.tools.http import LEARNING, RECOMMENDATION, ToolHttpError


def course_url(course_id: str) -> str:
    return f"{settings.WEB_APP_BASE_URL.rstrip('/')}/courses/{course_id}"


async def learning_search_courses(
    ctx: RunContext[AgentDeps],
    query: str,
    category_id: str | None = None,
    max_price: float | None = None,
    min_rating: float | None = None,
    limit: int = 5,
) -> dict[str, Any]:
    """Search published courses by topic or meaning, not only by title.

    Args:
        query: What the learner wants to learn, in their words.
        category_id: Only courses of this category, if the learner named one.
        max_price: Only courses at or under this price in VND.
        min_rating: Only courses rated at least this, 0 to 5.
        limit: How many courses to return, 1 to 5.
    """
    limit = max(1, min(limit, 5))
    try:
        body = await ctx.deps.client.request(
            RECOMMENDATION, "GET", "/api/v1/recommendations/search", ctx.deps.user.token,
            params={"query": query, "categoryId": category_id, "maxPrice": max_price, "minRating": min_rating,
                    "limit": limit},
        )
        return {
            "query": query,
            # False: nothing matched the topic; these only satisfy the filters, so say so.
            "topicMatched": body.get("topicMatched", True),
            "results": [_ranked_view(course) for course in body.get("results") or []],
        }
    except ToolHttpError as exc:
        if not exc.retryable:
            raise ModelRetry(exc.for_model()) from exc
    # Ranked search is down: keyword search over learning's catalog keeps the learner served.
    params = {"query": query, "categoryId": category_id, "priceTo": max_price, "rating": min_rating,
              "size": limit, "page": 1}
    body = await _call(ctx, "GET", "/api/v1/courses", params=params)
    courses = body.get("data", []) if isinstance(body, dict) else body
    return {"query": query, "topicMatched": bool(courses), "fallback": "keyword",
            "results": [_course_view(course) for course in courses or []]}


async def learning_get_course_curriculum(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any]:
    """The sections and lessons of one course, with the lesson ids a learning path needs.

    Args:
        course_id: An id returned by learning_search_courses.
    """
    body = await _call(ctx, "GET", f"/api/v1/courses/{course_id}/curriculum")
    return {
        "courseId": course_id,
        "sections": [
            {
                "title": section.get("title"),
                "lessons": [
                    {"lessonId": lesson.get("id"), "title": lesson.get("title"), "durationSec": lesson.get("duration")}
                    for lesson in section.get("lessons") or []
                ],
            }
            for section in body.get("sections") or []
        ],
    }


async def _call(ctx: RunContext[AgentDeps], method: str, path: str, **kwargs) -> Any:
    try:
        return await ctx.deps.client.request(LEARNING, method, path, ctx.deps.user.token, **kwargs)
    except ToolHttpError as exc:
        if exc.retryable:
            return {"error": exc.for_model()}
        raise ModelRetry(exc.for_model()) from exc


def _ranked_view(course: dict[str, Any]) -> dict[str, Any]:
    return {
        "courseId": course.get("courseId"),
        "title": course.get("title"),
        "description": (course.get("description") or "")[:300],
        "category": course.get("categoryName"),
        "price": course.get("discountedPrice") or course.get("price"),
        "rating": course.get("rating"),
        "durationMin": course.get("duration"),
        "inSubscription": course.get("isInSubscription"),
        # ENROLLED, FREE, SUBSCRIPTION_INCLUDED or PURCHASE_REQUIRED, for this learner.
        "access": course.get("access"),
        "url": course.get("url") or (course_url(course["courseId"]) if course.get("courseId") else None),
    }


def _course_view(course: dict[str, Any]) -> dict[str, Any]:
    # Only what helps the model choose; the full record would cost tokens and leak instructor emails.
    return {
        "courseId": course.get("id"),
        "title": course.get("title"),
        "description": (course.get("description") or "")[:300],
        "category": (course.get("category") or {}).get("name"),
        "price": course.get("discountedPrice") or course.get("price"),
        "rating": course.get("rating"),
        "durationMin": course.get("duration"),
        "inSubscription": course.get("isInSubscription"),
        "url": course_url(course["id"]) if course.get("id") else None,
    }
