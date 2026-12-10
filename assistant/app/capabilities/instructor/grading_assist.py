"""Suggest a rubric grade for one submission; the instructor's grader fills it in as a draft and they save it themselves."""

from typing import Any

from pydantic import BaseModel, Field
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, LegalClass, Persona, RiskTier, registry
from app.agent.turns import called, returned
from app.capabilities.instructor.common import call_learning
from app.security.untrusted import untrusted


GRADING_SUGGESTION = "GRADING_SUGGESTION"
MAX_TEXT_CHARS = 20_000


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
                             "textReadable": a.get("textReadable")} for a in submission.get("attachments") or []],
        },
    }


async def grading_read_attachment(ctx: RunContext[AgentDeps], attachment_id: str) -> dict[str, Any]:
    """The text of one attachment of the open submission, when it is textReadable.

    Args:
        attachment_id: An attachmentId from grading_get_submission.
    """
    _, submission_id = _ids(ctx)
    body = await call_learning(
        ctx, "GET", f"/api/v1/assessments/assignment-submissions/{submission_id}/attachments/{attachment_id}/text")
    if "error" in body:
        return body
    content = body.get("content") or ""
    return {"attachmentId": attachment_id, "content": untrusted(content, "learner_attachment", MAX_TEXT_CHARS),
            "truncated": len(content) > MAX_TEXT_CHARS}


async def grading_suggest(
    ctx: RunContext[AgentDeps], criterion_scores: list[CriterionSuggestion], feedback: str
) -> dict[str, Any]:
    """Hand the suggestion to the instructor's grader. It fills the inputs as a draft; nothing is saved.
    Give every rubric criterion exactly once, with a reason quoting or pointing at the work.

    Args:
        criterion_scores: One entry per criterion: its criterionId, points (0..maxPoints) and the reason.
        feedback: Feedback to the learner, in their language, kind and specific.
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
