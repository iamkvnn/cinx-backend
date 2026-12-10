"""Background work on the model its owner chose: the credit hold it needs, or none on the owner's own key."""

import uuid
from datetime import timedelta

from pydantic_ai import RunUsage
from pydantic_ai.exceptions import ModelAPIError
from sqlalchemy.ext.asyncio import AsyncSession

from app.billing.credits import CreditService, credits_for
from app.models.errors import KEY_INVALID, key_failure
from app.models.service import ModelCatalog, Resolved


class JobHold:
    """One job attempt's credit hold. On the user's own key nothing is held and nothing is charged."""

    def __init__(self, credits: CreditService, resolved: Resolved):
        self.credits = credits
        self.resolved = resolved
        self.reservation: str | None = None

    async def reserve(self, user_id: str, cap: int, hold_for: timedelta) -> None:
        if self.resolved.own_key:
            return
        # one hold per attempt: a retry must not reuse the key of the hold its failed attempt released
        self.reservation = str(uuid.uuid4())
        await self.credits.reserve(user_id, self.reservation, cap, hold_for=hold_for)

    def used(self, usage: RunUsage) -> int:
        return credits_for(self.resolved.name, usage.input_tokens or 0, usage.output_tokens or 0, self.resolved.weights)

    async def settle(self, usage: RunUsage | None) -> int:
        """Charge what was used (nothing when `usage` is None) and free the rest."""
        if self.reservation is None:
            return 0
        return await self.credits.settle(self.reservation, self.used(usage) if usage else 0)


async def key_refusal(db: AsyncSession, resolved: Resolved, exc: ModelAPIError) -> tuple[str, str] | None:
    """(error, reason) when the job's own-key model was refused; the key is marked for replacement when it is the key."""
    refusal = key_failure(exc) if resolved.own_key else None
    if refusal and refusal[0] == KEY_INVALID:
        await db.rollback()
        await ModelCatalog(db).refused(resolved.key_id)
    return refusal
