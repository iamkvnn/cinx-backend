"""What every admin tool shares."""

from typing import Any

from pydantic_ai import RunContext

from app.agent.deps import AgentDeps


def has(ctx: RunContext[AgentDeps], permission: str) -> bool:
    return ctx.deps.user.has(permission)
