from typing import Any

from fastapi import APIRouter, Depends, Query
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.actions.entities import PendingAction
from app.actions.execution import ActionExecutor
from app.actions.service import ActionService
from app.actions.types import ActionStatus, ApproverRule, action_types
from app.actions.workflow import run_action
from app.agent.registry import registry
from app.core.database import SessionLocal, get_db
from app.core.problem import ProblemDetailException
from app.security.auth import RequestUser, current_user, require_permission


router = APIRouter(prefix="/api/v1/assistant/pending-actions", tags=["assistant-actions"])

APPROVE_SELF = "assistant.action.approve.self"
USE_LEARNER = "assistant.agent.use.learner"
# the capability whose action types a learner may draft by hand (the path workspace)
DRAFT_CAPABILITY = "learner.learning_path"


class DecisionRequest(BaseModel):
    version: int = Field(ge=1)
    reason: str | None = Field(default=None, max_length=1000)


class RevisionRequest(BaseModel):
    version: int = Field(ge=1)
    payload: dict[str, Any]


class DraftRequest(BaseModel):
    type: str = Field(min_length=1, max_length=80)
    payload: dict[str, Any]
    session_id: str | None = Field(default=None, alias="sessionId", max_length=36)


@router.post("", status_code=201)
async def create_draft(request: DraftRequest, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """Start a learning path draft by hand; without a sessionId a new assistant session holds it."""
    require_permission(user, USE_LEARNER)
    capability = registry.get(DRAFT_CAPABILITY)
    if capability is None:
        raise ProblemDetailException(503, "CAPABILITY_UNAVAILABLE", "Learning path drafts are not available")
    action = await ActionService(db).draft(capability=capability, type_id=request.type, payload=request.payload,
                                           actor=user, session_id=request.session_id)
    return view(action)


@router.get("/{action_id}/revisions")
async def list_revisions(action_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    rows = await ActionService(db).revisions(action_id, user)
    return {"items": [{"version": r.version, "payload": r.payload, "preview": r.preview, "author": r.author,
                       "createdAt": r.created_at.isoformat()} for r in rows]}


@router.get("")
async def list_actions(
    status: ActionStatus | None = None,
    session_id: str | None = Query(default=None, alias="sessionId", max_length=36),
    limit: int = Query(default=20, ge=1, le=100),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    service = ActionService(db)
    actions = await service.list_visible(user, status, limit, session_id)
    origins = await service.origins([action.id for action in actions])
    return {"items": [view(action, origins.get(action.id)) for action in actions]}


@router.patch("/{action_id}")
async def revise(
    action_id: str,
    request: RevisionRequest,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """Edit a pending draft by hand; returns the action at its next version."""
    require_permission(user, APPROVE_SELF)
    return view(await ActionService(db).revise(action_id, user, request.version, request.payload))


@router.get("/{action_id}")
async def get_action(action_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    action = await ActionService(db).get_visible(action_id, user)
    if (action.error_code == "RECONCILIATION_REQUIRED" and action.type == "learning_path.create"
            and action.decided_by == user.user_id):
        await db.refresh(action, with_for_update=True)
        if action.error_code == "RECONCILIATION_REQUIRED":
            await ActionExecutor(SessionLocal).reconcile(db, action, user.token)
    return view(action)


@router.post("/{action_id}/approve")
async def approve(
    action_id: str,
    request: DecisionRequest,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """Approve and carry out the action now, with the approver's own authority."""
    service = ActionService(db, runner=lambda key, token: run_action(key, token, request.version))
    await _require_decider(service, action_id, user)
    return view(await service.approve(action_id, user, request.version))


@router.post("/{action_id}/reject")
async def reject(
    action_id: str,
    request: DecisionRequest,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    service = ActionService(db)
    await _require_decider(service, action_id, user)
    return view(await service.reject(action_id, user, request.version, request.reason))


async def _require_decider(service: ActionService, action_id: str, user: RequestUser) -> None:
    action = await service.get_visible(action_id, user)
    if action.approver_rule == ApproverRule.SELF.value:
        require_permission(user, APPROVE_SELF)


def view(action: PendingAction, origin: str | None = None) -> dict:
    return {
        # ASSISTANT or LEARNER wrote the first version; only the list carries it
        "origin": origin,
        "id": action.id,
        "operationId": action.idempotency_key,
        "type": action.type,
        "version": action.version,
        "status": action.status,
        "capabilityId": action.capability_id,
        "sessionId": action.session_id,
        "preview": action.preview,
        # the draft itself, for a screen that edits it (the path workspace); visible to the same people as the action
        "payload": action.payload,
        "approverRule": action.approver_rule,
        "requiresMfa": action.requires_mfa,
        "result": action.result,
        "errorCode": action.error_code,
        "errorDetail": action.error_detail,
        "expiresAt": action.expires_at.isoformat(),
        "createdAt": action.created_at.isoformat(),
        "decidedAt": action.decided_at.isoformat() if action.decided_at else None,
        # what the executed write changed, so the client refreshes and marks exactly that
        "changed": _changes(action),
    }


def _changes(action: PendingAction) -> list[dict]:
    if action.status != ActionStatus.EXECUTED.value:
        return []
    try:
        declared = action_types.get(action.type).changes
    except ValueError:
        return []
    return declared(action.payload or {}, action.result or {}) if declared else []
