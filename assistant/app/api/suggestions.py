"""Background suggestions as the business screens read them, what people did with them, and their switches."""

from datetime import datetime, timezone
from typing import Literal

from fastapi import APIRouter, Depends, Query
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.database import get_db
from app.core.metrics import SUGGESTION_OUTCOMES
from app.core.problem import ProblemDetailException
from app.materials.service import ensure_course_editor
from app.security.auth import RequestUser, current_user, require_permission
from app.suggestions.entities import AiAutomationSetting, AiSuggestion
from app.suggestions.kinds import KINDS, Kind, SkipSuggestion
from app.suggestions.service import input_hash, subject_of
from app.tools.http import LEARNING, ToolHttpError, service_client


router = APIRouter(prefix="/api/v1/assistant", tags=["assistant-suggestions"])

REVIEW = "learning.course.review.any"
USE_INSTRUCTOR = "assistant.agent.use.instructor"


def _kind(kind_id: str) -> Kind:
    kind = KINDS.get(kind_id)
    if kind is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Unknown suggestion kind")
    return kind


async def _may_read(user: RequestUser, kind: Kind, course_id: str) -> None:
    if kind.viewer == "ADMIN":
        require_permission(user, REVIEW)
    else:
        require_permission(user, USE_INSTRUCTOR)
        await ensure_course_editor(service_client, user, course_id)


def _view(row: AiSuggestion) -> dict:
    return {"id": row.id, "kind": row.kind, "subjectType": row.subject_type, "subjectId": row.subject_id,
            "status": row.status, "skipReason": row.skip_reason, "payload": row.payload, "outcome": row.outcome,
            "createdAt": row.created_at.isoformat(), "updatedAt": row.updated_at.isoformat()}


@router.get("/suggestions")
async def latest_suggestion(kind: str = Query(...), subjectId: str = Query(..., min_length=1, max_length=64),
                            db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """The newest suggestion for one subject, or null; the screen shows its state, never a blank."""
    found = _kind(kind)
    row = await db.scalar(select(AiSuggestion).where(AiSuggestion.kind == found.id, AiSuggestion.subject_id == subjectId)
                          .order_by(AiSuggestion.created_at.desc()).limit(1))
    if row is None:
        # the permission is still checked, so a missing row says nothing to someone who may not read it
        if found.viewer == "ADMIN":
            require_permission(user, REVIEW)
        else:
            require_permission(user, USE_INSTRUCTOR)
        return {"suggestion": None}
    await _may_read(user, found, row.course_id)
    if row.status == "READY" and row.input_hash and not row.outcome:
        try:
            current = await found.read(subject_of(row))
            if input_hash(current) != row.input_hash:
                return {"suggestion": None}
        except SkipSuggestion:
            return {"suggestion": None}
    return {"suggestion": _view(row)}


class OutcomeRequest(BaseModel):
    outcome: Literal["ACCEPTED", "EDITED", "DISMISSED"]


async def _require_fresh(row: AiSuggestion, outcome: str) -> None:
    """Refuses an outcome on a suggestion whose source changed since it was made."""
    if not row.input_hash:
        return
    kind = _kind(row.kind)
    reader = kind.read_outcome if outcome != "DISMISSED" and kind.read_outcome else kind.read
    try:
        current = await reader(subject_of(row))
    except SkipSuggestion:
        current = None
    if current is None or input_hash(current) != row.input_hash:
        raise ProblemDetailException(409, "SUGGESTION_STALE", "The source changed. Refresh the suggestion.")


@router.post("/suggestions/{suggestion_id}/outcome")
async def record_outcome(suggestion_id: str, request: OutcomeRequest, db: AsyncSession = Depends(get_db),
                         user: RequestUser = Depends(current_user)):
    """What the person did with a ready suggestion; the acceptance rate is the quality signal the evals use."""
    row = await db.get(AiSuggestion, suggestion_id, with_for_update=True)
    if row is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Suggestion not found")
    await _may_read(user, _kind(row.kind), row.course_id)
    if row.status != "READY":
        raise ProblemDetailException(409, "SUGGESTION_NOT_READY", "Only a ready suggestion can be used or dismissed")
    if row.outcome:
        if row.outcome == request.outcome and row.outcome_by == user.user_id:
            return {"suggestion": _view(row)}
        raise ProblemDetailException(409, "CONFLICT", "The suggestion has already been handled")
    latest = await db.scalar(select(AiSuggestion.id).where(
        AiSuggestion.kind == row.kind, AiSuggestion.subject_id == row.subject_id
    ).order_by(AiSuggestion.created_at.desc(), AiSuggestion.id.desc()).limit(1))
    if latest != row.id:
        raise ProblemDetailException(409, "CONFLICT", "A newer suggestion exists")
    await _require_fresh(row, request.outcome)
    row.outcome, row.outcome_by, row.updated_at = request.outcome, user.user_id, datetime.now(timezone.utc)
    await db.commit()
    SUGGESTION_OUTCOMES.labels(row.kind, request.outcome.lower()).inc()
    return {"suggestion": _view(row)}


async def _may_switch(user: RequestUser, scope: str, scope_id: str, course_id: str) -> None:
    require_permission(user, USE_INSTRUCTOR)
    await ensure_course_editor(service_client, user, course_id)
    if scope == "ASSIGNMENT":
        # learning answers 404 unless the caller grades this assignment, so no one switches another course's
        try:
            await service_client.request(LEARNING, "GET", f"/api/v1/assessments/assignments/{scope_id}/grading", user.token)
        except ToolHttpError as exc:
            if exc.status in (403, 404):
                raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Assignment not found") from exc
            raise ProblemDetailException(503, "UPSTREAM_UNAVAILABLE", "Learning is unreachable", retryable=True) from exc


@router.get("/automation-settings")
async def automation_settings(scope: Literal["COURSE", "ASSIGNMENT"], scopeId: str = Query(..., max_length=64),
                              courseId: str = Query(..., max_length=64), db: AsyncSession = Depends(get_db),
                              user: RequestUser = Depends(current_user)):
    """Every kind switched at this scope, with its default when no one has set it."""
    await _may_switch(user, scope, scopeId, courseId)
    items = []
    for kind in (k for k in KINDS.values() if k.setting_scope == scope):
        setting = await db.get(AiAutomationSetting, (scope, scopeId, kind.id))
        items.append({"kind": kind.id, "enabled": kind.default_on if setting is None else setting.enabled,
                      "default": setting is None})
    return {"items": items}


class SwitchRequest(BaseModel):
    scope: Literal["COURSE", "ASSIGNMENT"]
    scopeId: str = Field(min_length=1, max_length=64)
    courseId: str = Field(min_length=1, max_length=64)
    kind: str = Field(min_length=1, max_length=30)
    enabled: bool


@router.put("/automation-settings")
async def set_automation(request: SwitchRequest, db: AsyncSession = Depends(get_db),
                         user: RequestUser = Depends(current_user)):
    kind = _kind(request.kind)
    if kind.setting_scope != request.scope:
        raise ProblemDetailException(400, "SCOPE_NOT_SWITCHABLE", "This kind is not switched at that scope")
    await _may_switch(user, request.scope, request.scopeId, request.courseId)
    now = datetime.now(timezone.utc)
    setting = await db.get(AiAutomationSetting, (request.scope, request.scopeId, kind.id))
    if setting is None:
        setting = AiAutomationSetting(scope_type=request.scope, scope_id=request.scopeId, kind=kind.id,
                                      enabled=request.enabled, updated_by=user.user_id, updated_at=now)
        db.add(setting)
    else:
        setting.enabled, setting.updated_by, setting.updated_at = request.enabled, user.user_id, now
    await db.commit()
    return {"kind": kind.id, "enabled": setting.enabled, "default": False}
