"""Suggest a rubric grade for one submission; the instructor's grader fills it in as a draft and they save it themselves."""

import asyncio
from typing import Any

import httpx
from pydantic import BaseModel, Field
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, LegalClass, Persona, RiskTier, registry
from app.agent.turns import called, returned
from app.capabilities.instructor.common import call_learning
from app.core.config import settings
from app.core.http_clients import internal_get
from app.materials.extract import PDF, UnsupportedMaterial, extract
from app.security.service_token import service_access_token
from app.security.untrusted import untrusted
from app.tools.http import ToolHttpError


GRADING_SUGGESTION = "GRADING_SUGGESTION"
MAX_TEXT_CHARS = 20_000


def is_pdf(file_name: str | None) -> bool:
    return (file_name or "").lower().endswith(".pdf")


async def submission_pdf_text(submission_id: str, attachment_id: str, file_name: str,
                              transport: httpx.AsyncBaseTransport | None = None) -> str | None:
    """A submitted PDF's text, page by page; None when the file is gone or has no text, such as a scan.

    Raises ToolHttpError when learning cannot serve it for now.
    """
    token = await service_access_token("cinx-learning-internal")
    try:
        response = await internal_get(
            settings.LEARNING_SERVICE_BASE_URL, token,
            f"/internal/assessments/submissions/{submission_id}/attachments/{attachment_id}/content",
            accept=None, transport=transport, timeout=settings.LEARNING_INTERNAL_TIMEOUT_SECONDS)
    except httpx.HTTPError as exc:
        raise ToolHttpError(503, "UPSTREAM_UNAVAILABLE", "learning is unreachable", True) from exc
    if response.status_code == 404:
        return None
    if response.status_code >= 400:
        raise ToolHttpError(response.status_code, "UPSTREAM_REFUSED", f"learning answered {response.status_code}",
                            response.status_code >= 500)
    try:
        units = await asyncio.to_thread(extract, response.content, PDF, file_name)
    except UnsupportedMaterial:
        return None
    return "\n".join(f"[{unit.locator}] {unit.text}" for unit in units)[:MAX_TEXT_CHARS] or None


class CriterionSuggestion(BaseModel):
    criterionId: str = Field(max_length=64)
    points: float = Field(ge=0)
    reason: str = Field(min_length=1, max_length=500)


def _ids(ctx: RunContext[AgentDeps]) -> tuple[str, str]:
    lesson_id, submission_id = ctx.deps.context.lessonId, ctx.deps.context.submissionId
    if not lesson_id or not submission_id:
        raise ModelRetry("No submission open: ask the instructor to open the submission they want a suggestion for.")
    return lesson_id, submission_id


async def _grading(ctx: RunContext[AgentDeps]) -> tuple[dict[str, Any], dict[str, Any] | None]:
    lesson_id, submission_id = _ids(ctx)
    body = await call_learning(ctx, "GET", f"/api/v1/assessments/assignments/{lesson_id}/grading")
    if "error" in body:
        return body, None
    submission = next((s for s in body.get("submissions") or [] if s.get("id") == submission_id), None)
    return body, submission


async def grading_get_submission(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The assignment, its rubric (criteria with maxPoints) and the open submission's text and attachments.
    The learner's name and avatar are left out on purpose: grade the work, not the person."""
    body, submission = await _grading(ctx)
    if "error" in body:
        return body
    if submission is None:
        return {"error": "The open submission is not in this assignment. Say so."}
    return {
        "assignment": {"title": body.get("title"), "description": body.get("description")},
        "criteria": [{"criterionId": c.get("id"), "title": c.get("title"), "description": c.get("description"),
                      "maxPoints": c.get("maxPoints")} for c in body.get("criteria") or []],
        "submission": {
            "submissionId": submission.get("id"),
            "content": untrusted(submission.get("content"), "learner_submission"),
            "attachments": [{"attachmentId": a.get("id"), "fileName": untrusted(a.get("fileName"), "learner_file_name"),
                             "textReadable": bool(a.get("textReadable")) or is_pdf(a.get("fileName"))}
                            for a in submission.get("attachments") or []],
        },
    }


async def grading_read_attachment(ctx: RunContext[AgentDeps], attachment_id: str) -> dict[str, Any]:
    """The text of one attachment of the open submission, when it is textReadable.

    Args:
        attachment_id: An attachmentId from grading_get_submission.
    """
    # the grading view is read with the instructor's token, so a PDF is fetched only from a submission they may grade
    body, submission = await _grading(ctx)
    if "error" in body:
        return body
    file = next((a for a in (submission or {}).get("attachments") or [] if a.get("id") == attachment_id), None)
    if file is None:
        return {"error": "That attachment is not part of the open submission."}
    _, submission_id = _ids(ctx)
    if is_pdf(file.get("fileName")):
        try:
            content = await submission_pdf_text(submission_id, attachment_id, file["fileName"])
        except ToolHttpError as exc:
            return {"error": exc.for_model()}
        if content is None:
            return {"error": "No text can be read from this PDF, such as a scan. Say so."}
    else:
        body = await call_learning(
            ctx, "GET", f"/api/v1/assessments/assignment-submissions/{submission_id}/attachments/{attachment_id}/text")
        if "error" in body:
            return body
        content = body.get("content") or ""
    return {"attachmentId": attachment_id, "content": untrusted(content, "learner_attachment", MAX_TEXT_CHARS),
            "truncated": len(content) > MAX_TEXT_CHARS}


async def grading_suggest(
    ctx: RunContext[AgentDeps], criterion_scores: list[CriterionSuggestion], feedback: str, instructor_note: str = ""
) -> dict[str, Any]:
    """Hand the suggestion to the instructor's grader. It fills the inputs as a draft; nothing is saved.
    Give every rubric criterion exactly once, with a reason quoting or pointing at the work.

    Args:
        criterion_scores: One entry per criterion: its criterionId, points (0..maxPoints) and the reason.
        feedback: Feedback to the learner only, in their language, kind and specific. Nothing meant for the instructor:
            never that a file could not be read.
        instructor_note: What only the instructor should know, such as a file you could not read; empty when nothing.
    """
    body, submission = await _grading(ctx)
    if "error" in body:
        return body
    if submission is None:
        return {"error": "The open submission is not in this assignment. Say so."}
    criteria = {c.get("id"): c for c in body.get("criteria") or []}
    given = [s.criterionId for s in criterion_scores]
    if len(given) != len(set(given)) or set(given) != set(criteria):
        raise ModelRetry(f"Score every criterion exactly once. The criterionIds are: {sorted(criteria)}.")
    for score in criterion_scores:
        max_points = criteria[score.criterionId].get("maxPoints") or 0
        if score.points > max_points:
            raise ModelRetry(f"{score.criterionId} allows at most {max_points} points; you gave {score.points}.")
    if not feedback.strip():
        raise ModelRetry("Write the feedback to the learner too.")
    return {
        "status": GRADING_SUGGESTION,
        "suggestion": {
            "submissionId": submission.get("id"),
            "criterionScores": [s.model_dump() for s in criterion_scores],
            "feedback": feedback.strip()[:5000],
            "instructorNote": instructor_note.strip()[:1000],
        },
    }


def _read_failed(turn) -> bool:
    """The submission could not be read (not in this assignment, no access): there is nothing to grade."""
    return any(
        returned(part) and part.tool_name == "grading_get_submission"
        and isinstance(part.content, dict) and "error" in part.content
        for message in turn
        for part in message.parts
    )


def _suggestion_given(turn, deps) -> str | None:
    if called(turn, {"grading_suggest"}) or _read_failed(turn):
        return None
    return "Read the submission with grading_get_submission, then hand the grade to grading_suggest."


toolset = FunctionToolset([grading_get_submission, grading_read_attachment, grading_suggest],
                          id="instructor.grading_assist")

grading_assist = registry.register(
    Capability(
        id="instructor.grading_assist",
        persona=Persona.INSTRUCTOR,
        title="Suggest a grade for this submission",
        description="Score the open submission against its rubric and draft the feedback, for the instructor to "
                    "check and save.",
        instructions=(
            "Read the submission and every readable attachment before scoring. Score each rubric criterion on the "
            "evidence alone; in each reason point at the part of the work it rests on. Do not guess at work you "
            "could not read: say which attachment was unreadable and score only what you saw. Then call "
            "grading_suggest once. Your final message is one or two lines to the instructor saying the suggestion "
            "is in the grader and that the grade is theirs to decide."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_GRADING.value}),
        permissions=frozenset({"learning.submission.grade.own"}),
        risk=RiskTier.HIGH,
        legal_class=LegalClass.HIGH_RISK_CANDIDATE,
        enabled_by_default=False,
        completion_check=_suggestion_given,
    )
)
