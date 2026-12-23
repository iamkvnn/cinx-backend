"""Read tools every instructor capability shares: the course draft, its curriculum, and the instructor's materials."""

from typing import Any

from pydantic_ai import ModelRetry, RunContext

from app.agent.deps import AgentDeps
from app.knowledge.embedder import EmbeddingError
from app.materials.service import ensure_course_editor
from app.tools.http import COMMERCE, LEARNING, ToolHttpError, Upstream


MATERIAL_SOURCE = "MATERIAL"
TRANSCRIPT_SOURCE = "TRANSCRIPT"


def course_on_screen(ctx: RunContext[AgentDeps]) -> str:
    course_id = ctx.deps.context.courseId
    if not course_id:
        raise ModelRetry("No course on screen: ask the instructor to open the course first.")
    return course_id


async def call_learning(ctx: RunContext[AgentDeps], method: str, path: str, **kwargs) -> Any:
    """Learning re-checks the instructor's role on the course; a refusal is said plainly, never worked around."""
    return await _call(ctx, LEARNING, method, path, **kwargs)


async def call_commerce(ctx: RunContext[AgentDeps], method: str, path: str, **kwargs) -> Any:
    """The instructor's own order figures; commerce answers only for the caller's courses."""
    return await _call(ctx, COMMERCE, method, path, **kwargs)


async def _call(ctx: RunContext[AgentDeps], upstream: Upstream, method: str, path: str, **kwargs) -> Any:
    try:
        return await ctx.deps.client.request(upstream, method, path, ctx.deps.user.token, **kwargs)
    except ToolHttpError as exc:
        return _failure(exc)


def _failure(exc: ToolHttpError) -> dict[str, Any]:
    if exc.status == 403:
        return {"error": f"{exc.code}: the instructor's role on this course does not allow this. Say so."}
    if exc.status == 404:
        return {"error": f"{exc.code}: nothing like that exists here (for example the lesson has no such content). Say what is missing; "
                         "do not claim a permission problem."}
    if exc.retryable:
        return {"error": exc.for_model()}
    raise ModelRetry(exc.for_model()) from exc


async def _editor_read(ctx: RunContext[AgentDeps], course_id: str, suffix: str) -> dict[str, Any]:
    """The draft, or the published copy while a live course has no draft yet, as the course editor reads it."""
    try:
        return await ctx.deps.client.request(LEARNING, "GET", f"/api/v1/courses/{course_id}/draft{suffix}", ctx.deps.user.token)
    except ToolHttpError as exc:
        # any other failure must not pass off the older published copy as the draft
        if exc.status != 404:
            return _failure(exc)
        missing = _failure(exc)
    published = await call_learning(ctx, "GET", f"/api/v1/courses/{course_id}{suffix}")
    return missing if "error" in published else published


async def editor_course(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any]:
    return await _editor_read(ctx, course_id, "")


async def editor_curriculum(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any]:
    return await _editor_read(ctx, course_id, "/curriculum")


async def learning_get_course_draft(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The draft of the course on screen: title, description, outcomes, price and category."""
    course_id = course_on_screen(ctx)
    body = await editor_course(ctx, course_id)
    if "error" in body:
        return body
    return {
        "courseId": course_id,
        "title": body.get("title"),
        "description": body.get("description"),
        "outcomes": body.get("outcomes") or [],
        "category": (body.get("category") or {}).get("name"),
        "status": body.get("status"),
        **({"locked": "Waiting for review: nothing can be edited. Say so first; the instructor must withdraw the review "
                      "request before any change."} if body.get("publishStatus") == "WAITING_APPROVAL" else {}),
    }


async def learning_get_draft_curriculum(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The sections and lessons of the course draft, in order, with their ids and types."""
    course_id = course_on_screen(ctx)
    body = await editor_curriculum(ctx, course_id)
    if "error" in body:
        return body
    return {
        "courseId": course_id,
        "sections": [
            {"sectionId": s.get("id"), "title": s.get("title"),
             # lessonType, as course_propose_outline takes it: a model copies the shape it has just read
             "lessons": [{"lessonId": l.get("id"), "title": l.get("title"), "lessonType": l.get("lessonType")}
                         for l in s.get("lessons") or []]}
            for s in body.get("sections") or []
        ],
    }


# files this short are read whole: picking passages out of them only loses some
WHOLE_MATERIAL_CHARS = 20_000


async def materials_search(ctx: RunContext[AgentDeps], query: str) -> dict[str, Any]:
    """Search the files the instructor gave you for this course. Each excerpt opens with its [page] or [slide];
    cite the file name and that locator for every claim drawn from it. When the course's files are short, one
    search returns every passage: do not search again for more.

    Args:
        query: What to look for, in the instructor's words.
    """
    course_id = course_on_screen(ctx)
    if ctx.deps.search_knowledge is None:
        return {"available": False}
    try:
        await ensure_course_editor(ctx.deps.client, ctx.deps.user, course_id)
        passages = await ctx.deps.search_knowledge(query, MATERIAL_SOURCE, 8, course_id,
                                                    whole_under=WHOLE_MATERIAL_CHARS)
    except EmbeddingError:
        return {"error": "Material search is unavailable right now."}
    if not passages:
        return {"found": False, "note": "No matching passages for this query. Do not infer that no files exist or cite absent evidence. Follow the active capability rules."}
    for p in passages:
        prefix, sep, _ = p.content.partition("] ")
        locator = prefix[1:] if sep and prefix.startswith("[") and len(prefix) <= 24 else ""
        ctx.deps.material_refs[(p.document_id.removeprefix("material:"), locator)] = p.title
    return {"found": True, "results": [
        {"materialId": p.document_id.removeprefix("material:"), "file": p.title, "excerpt": p.content, "score": p.score,
         "segment": p.ordinal, "totalSegments": p.total_segments}
        for p in passages
    ]}
