from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.actions.service import ActionService
from app.agent.registry import registry
from app.core.config import settings
from app.core.database import get_db
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.security.auth import RequestUser, current_user, require_permission


router = APIRouter(prefix="/api/v1/assistant", tags=["assistant-governance"])

MANAGE_CAPABILITIES = "assistant.capability.manage.any"


class PolicyAcceptance(BaseModel):
    version: int = Field(ge=1)


class CapabilitySwitch(BaseModel):
    enabled: bool
    reason: str | None = Field(default=None, max_length=500)


@router.get("/ai-policy")
async def ai_policy(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    return {
        "currentVersion": settings.AI_POLICY_VERSION,
        "accepted": await GovernanceService(db).policy_accepted(user.user_id),
    }


@router.post("/ai-policy/acceptance")
async def accept_ai_policy(
    request: PolicyAcceptance, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)
):
    try:
        acceptance = await GovernanceService(db).accept_policy(user.user_id, request.version)
    except ValueError as exc:
        raise ProblemDetailException(409, "CONFLICT", str(exc)) from exc
    return {"version": acceptance.policy_version, "acceptedAt": acceptance.accepted_at.isoformat()}


@router.get("/admin/capabilities")
async def list_capabilities(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    require_permission(user, MANAGE_CAPABILITIES)
    disabled = await GovernanceService(db).disabled_ids()
    return {
        "items": [
            {
                "id": c.id,
                "persona": c.persona.value,
                "title": c.title,
                "enabled": c.id not in disabled,
                "risk": c.risk.value,
                "legalClass": c.legal_class.value,
                "writes": c.writes,
                "dailyQuota": c.daily_quota,
                "evalSuite": c.eval_suite,
            }
            for c in registry.all()
        ]
    }


@router.put("/admin/capabilities/{capability_id}")
async def switch_capability(
    capability_id: str,
    request: CapabilitySwitch,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """Kill switch: takes effect on the next turn, without a deploy."""
    require_permission(user, MANAGE_CAPABILITIES)
    if not user.mfa:
        raise ProblemDetailException(403, "MFA_STEP_UP_REQUIRED", "Confirm with multi-factor authentication first")
    try:
        state = await GovernanceService(db).set_enabled(capability_id, request.enabled, user.user_id, request.reason)
    except ValueError as exc:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", str(exc)) from exc
    expired = 0 if state.enabled else await ActionService(db).expire_for_capability(capability_id)
    return {"id": state.capability_id, "enabled": state.enabled, "updatedAt": state.updated_at.isoformat(),
            "expiredActions": expired}
