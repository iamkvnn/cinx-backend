"""Help a reviewer check a submitted course; the reviewer approves or rejects in the admin UI, never the copilot."""

import asyncio
from typing import Any

from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.knowledge.embedder import EmbeddingError
from app.tools.http import LEARNING, ToolHttpError


REVIEW = "learning.course.review.any"


def _course(ctx: RunContext[AgentDeps]) -> str:
    if not ctx.deps.context.courseId:
        raise ModelRetry("No course on screen: ask the reviewer to open the course under review.")
    return ctx.deps.context.courseId


async def _get(ctx: RunContext[AgentDeps], path: str) -> Any:
    try:
        return await ctx.deps.client.request(LEARNING, "GET", path, ctx.deps.user.token)
    except ToolHttpError as exc:
        return {"error": exc.for_model()}


async def review_get_submission(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The submitted draft: title, description, outcomes, price, what is still missing, and what changed."""
    course_id = _course(ctx)
    draft, readiness, changes = await asyncio.gather(
        _get(ctx, f"/api/v1/admin/courses/{course_id}/draft"),
        _get(ctx, f"/api/v1/admin/courses/{course_id}/readiness"),
        _get(ctx, f"/api/v1/admin/courses/{course_id}/draft/changes"),
    )
    if isinstance(draft, dict) and "error" not in draft:
        draft = {k: draft.get(k) for k in ("id", "title", "description", "outcomes", "price", "discountedPrice",
                                            "hasCertificate", "status", "publishStatus")}
    return {"draft": draft, "readiness": readiness, "changes": changes}


async def review_get_curriculum(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The submitted curriculum: sections and lessons with ids, types and durations."""
    course_id = _course(ctx)
    body = await _get(ctx, f"/api/v1/admin/courses/{course_id}/draft/curriculum")
    if "error" in body:
        return body
    return {"sections": [
        {"title": s.get("title"), "lessons": [{"lessonId": l.get("id"), "title": l.get("title"), "type": l.get("lessonType"),
                                               "durationSec": l.get("duration")} for l in s.get("lessons") or []]}
        for s in body.get("sections") or []]}


async def review_policy_search(ctx: RunContext[AgentDeps], question: str) -> dict[str, Any]:
    """Search CINX policies (content rules, pricing, certificates) for what a course must meet.

    Args:
        question: The rule to look up, as a short query.
    """
    if ctx.deps.search_knowledge is None:
        return {"available": False}
    try:
        passages = await ctx.deps.search_knowledge(question, "POLICY", 5)
    except EmbeddingError:
        return {"error": "Policy search is unavailable right now."}
    return {"passages": [{"title": p.title, "text": p.content} for p in passages]}


toolset = FunctionToolset([review_get_submission, review_get_curriculum, review_policy_search],
                          id="admin.course_review")

course_review = registry.register(
    Capability(
        id="admin.course_review",
        persona=Persona.ADMIN,
        title="Check a submitted course",
        description="A checklist of policy, completeness for the course under review.",
        instructions=(
            "Read the submission, the curriculum and the policies. Video and subtitle quality cannot be checked here; say so if asked. "
            "Answer as a checklist: each item Pass / Needs changes / Unclear (written Đạt / Cần sửa / Chưa rõ in a Vietnamese reply), with the evidence (field, lesson, policy title). "
            "Flag what a reviewer should open themselves. You never approve or reject: the reviewer decides in the admin "
            "screen with MFA. Do not judge teaching quality beyond what the policies say."
        ),
        toolset=toolset,
        placements=frozenset({Placement.ADMIN_COURSE_REVIEW.value}),
        permissions=frozenset({REVIEW}),
    )
)
