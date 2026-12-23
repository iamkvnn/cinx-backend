"""Reading a course the way its editor shows it."""

from typing import Any

from app.tools.http import LEARNING, ServiceClient, ToolHttpError


async def editable_or_published(client: ServiceClient, token: str, course_id: str, suffix: str = "") -> Any:
    """The draft, or the published copy while a live course has no draft yet; learning makes one on the first write.

    Args:
        suffix: "" for the course, "/curriculum" for its sections and lessons.
    """
    try:
        return await client.request(LEARNING, "GET", f"/api/v1/courses/{course_id}/draft{suffix}", token)
    except ToolHttpError as exc:
        if exc.status != 404:
            raise
    return await client.request(LEARNING, "GET", f"/api/v1/courses/{course_id}{suffix}", token)
