"""What every admin tool shares: the MFA gate for data an admin sees only with fresh MFA."""

from typing import Any

from pydantic_ai import RunContext

from app.agent.deps import AgentDeps


def mfa_missing(ctx: RunContext[AgentDeps]) -> dict[str, Any] | None:
    """The data behind this tool needs MFA in the last 15 minutes; without it the panel asks to sign in again."""
    if ctx.deps.user.mfa:
        return None
    return {"error": "MFA_STEP_UP_REQUIRED",
            "note": "This needs a recent two-step sign-in. Tell the admin to sign in again with MFA, then ask again."}


def has(ctx: RunContext[AgentDeps], permission: str) -> bool:
    return ctx.deps.user.has(permission)
