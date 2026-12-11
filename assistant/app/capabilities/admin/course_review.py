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
# a word the speech model was less sure of than this is counted as doubtful
LOW_CONFIDENCE = 0.6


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


async def review_subtitle_quality(ctx: RunContext[AgentDeps], lesson_id: str) -> dict[str, Any]:
    """Subtitle tracks of one video lesson and, for machine-made ones, the share of words the speech model doubted.

    Args:
        lesson_id: A video lessonId from review_get_curriculum.
    """
    base = f"/api/v1/courses/{_course(ctx)}/lessons/{lesson_id}/videos/subtitles"
    tracks = await _get(ctx, base)
    if not isinstance(tracks, list):
        return tracks if isinstance(tracks, dict) else {"tracks": []}
    out = []
    for track in tracks:
        row = {"language": track.get("languageCode"), "status": track.get("status"), "source": track.get("source"),
               "isDefault": track.get("isDefault")}
        if str(track.get("source") or "").startswith("AI"):
            words = await _get(ctx, f"{base}/{track.get('id')}/word-confidence")
            items = (words or {}).get("words") or [] if isinstance(words, dict) else []
            scored = [w.get("probability") for w in items if isinstance(w.get("probability"), (int, float))]
            row["doubtfulWordShare"] = round(sum(p < LOW_CONFIDENCE for p in scored) / len(scored), 3) if scored else None
        out.append(row)
    return {"lessonId": lesson_id, "tracks": out}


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


toolset = FunctionToolset([review_get_submission, review_get_curriculum, review_subtitle_quality, review_policy_search],
                          id="admin.course_review")

course_review = registry.register(
    Capability(
        id="admin.course_review",
        persona=Persona.ADMIN,
        title="Check a submitted course",
        description="A checklist of policy, completeness and subtitle quality for the course under review.",
        instructions=(
            "Read the submission, the curriculum and the policies, and check a sample of video lessons' subtitles. "
            "Answer as a checklist: each item Pass / Needs changes / Unclear (in the reviewer's language), with the evidence (field, lesson, policy title). "
            "Flag what a reviewer should open themselves. You never approve or reject: the reviewer decides in the admin "
            "screen with MFA. Do not judge teaching quality beyond what the policies say."
        ),
        toolset=toolset,
        placements=frozenset({Placement.ADMIN_COURSE_REVIEW.value}),
        permissions=frozenset({REVIEW}),
    )
)
