"""Deep links the agent offers instead of moving the page: every id is checked and every title read from the service."""

import re
from typing import Any

from app.agent.deps import AgentDeps
from app.tools.http import LEARNING, ToolHttpError


PATH_DRAFT_TYPES = frozenset({"learning_path.create"})
# a lesson without a known length still bounds the moment
MAX_SECONDS = 6 * 3600
MAX_PER_TURN = 3


def recommended_courses(deps: AgentDeps, answer: str) -> list[dict[str, Any]]:
    """Use only results mentioned in the answer, in answer order, including prefetched searches."""
    if not deps.course_cards or not deps.selected or deps.selected.id != "learner.course_search":
        return []
    text = " ".join(answer.casefold().split())
    matches = []
    for key, card in deps.course_cards.items():
        title = " ".join(card["title"].casefold().split())
        found = re.search(r"(?<!\w)" + re.escape(title) + r"(?!\w)|/courses/" + re.escape(key.casefold()) + r"(?![\w-])", text)
        if found:
            matches.append((found.start(), -len(title), found.end(), card))
    cards = []
    end = -1
    for start, _, stop, card in sorted(matches, key=lambda item: item[:2]):
        if start >= end:
            cards.append(card)
            end = stop
    return cards[:MAX_PER_TURN]


class LinkError(ValueError):
    """Why a link was refused, worded for the model."""


async def resolve(deps: AgentDeps, kind: str, path_id: str | None, course_id: str | None, lesson_id: str | None,
                  seconds: int | None) -> dict[str, Any]:
    if kind == "path":
        return await _path(deps, path_id)
    if kind == "workspace":
        return await _workspace(deps)
    if kind == "lesson":
        return await _lesson(deps, course_id, lesson_id, seconds)
    raise LinkError("kind is path, workspace or lesson.")


async def _path(deps: AgentDeps, path_id: str | None) -> dict[str, Any]:
    if not path_id:
        raise LinkError("A path link needs path_id from learning_get_my_paths.")
    paths = await _get(deps, "/api/v1/learning/paths") or []
    path = next((p for p in paths if str(p.get("id")) == path_id), None)
    if path is None:
        raise LinkError(f"{path_id} is not one of this learner's paths.")
    items = sorted(path.get("items") or [], key=lambda i: i.get("orderIndex") or 0)
    # where the learner is: the phase of the first lesson not done yet
    here = next((i.get("phase") for i in items if not i.get("isCompleted") and i.get("phase")), None)
    return {"kind": "path", "pathId": path_id, "title": path.get("title") or "", "subtitle": here}


async def _workspace(deps: AgentDeps) -> dict[str, Any]:
    draft = await deps.find_draft(PATH_DRAFT_TYPES) if deps.find_draft else None
    if draft is None:
        raise LinkError("This conversation has no path draft to open.")
    return {"kind": "workspace", "sessionId": deps.session_id, "title": draft["payload"].get("title") or ""}


async def _lesson(deps: AgentDeps, course_id: str | None, lesson_id: str | None, seconds: int | None) -> dict[str, Any]:
    if not course_id or not lesson_id:
        raise LinkError("A lesson link needs course_id and lesson_id from learning_get_course_curriculum.")
    body = await _get(deps, f"/api/v1/courses/{course_id}/curriculum") or {}
    for section in body.get("sections") or []:
        for lesson in section.get("lessons") or []:
            if str(lesson.get("id")) != lesson_id:
                continue
            length = lesson.get("videoDurationSeconds") or lesson.get("duration") or MAX_SECONDS
            if seconds is not None and not 0 <= seconds <= length:
                raise LinkError(f"seconds must be between 0 and {length} for this lesson.")
            return {"kind": "lesson", "courseId": course_id, "lessonId": lesson_id, "title": lesson.get("title") or "",
                    "subtitle": section.get("title"), "seconds": seconds}
    raise LinkError(f"{lesson_id} is not a lesson of {course_id}.")


async def _get(deps: AgentDeps, path: str) -> Any:
    try:
        return await deps.client.request(LEARNING, "GET", path, deps.user.token)
    except ToolHttpError as exc:
        raise LinkError(exc.for_model()) from exc
