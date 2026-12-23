"""AI credits: token usage priced per model, reserved before a turn and settled at what it really cost."""

import math
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone

from sqlalchemy import and_, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.billing.entities import CreditCounter, CreditReservation, UserEntitlement, UserFeature
from app.billing.projection import aware
from app.billing.rehydration import EntitlementRehydrator, entitlement_rehydrator
from app.core.business_time import BUSINESS_ZONE, business_now
from app.core.config import settings
from app.core.problem import ProblemDetailException


# the one CozX credit pool: learning, the Studio and background jobs all spend it
CREDIT_FEATURE = "assistant.credits"
TOKENS_PER_CREDIT = 1000


@dataclass(frozen=True)
class TokenWeights:
    """Cost of one token relative to one plain input token. Output is dearer: generation is the slow part."""

    input: float = 1.0
    output: float = 4.0


def weights_for(model_name: str) -> TokenWeights:
    configured = settings.LLM_MODEL_WEIGHTS.get(model_name)
    return TokenWeights(**configured) if configured else TokenWeights()


def credits_for(model_name: str, input_tokens: int, output_tokens: int, weights: TokenWeights | None = None) -> int:
    """ceil((input x w_in + output x w_out) / 1000); any model use costs at least one credit.

    `weights` are a catalog entry's own; without them the model's configured weights apply.
    """
    if input_tokens <= 0 and output_tokens <= 0:
        return 0
    weights = weights or weights_for(model_name)
    weighted = input_tokens * weights.input + output_tokens * weights.output
    return max(1, math.ceil(weighted / TOKENS_PER_CREDIT))


def period_key(feature: UserFeature, now: datetime) -> str:
    start, end = aware(feature.period_start), aware(feature.period_end)
    if (feature.reset_policy or "").upper() == "SUBSCRIPTION_PERIOD" and start and end and end > start:
        return f"SP:{start:%Y-%m-%dT%H:%M:%S}"
    return f"CM:{business_now(now):%Y-%m}"


def period_end(feature: UserFeature, now: datetime) -> datetime:
    """When the period `period_key` names ends, so the panel can say when credits come back."""
    start, end = aware(feature.period_start), aware(feature.period_end)
    if (feature.reset_policy or "").upper() == "SUBSCRIPTION_PERIOD" and start and end and end > start:
        return end
    local = business_now(now)
    return datetime(local.year + local.month // 12, local.month % 12 + 1, 1, tzinfo=BUSINESS_ZONE).astimezone(timezone.utc)


def _stale(entitlement: UserEntitlement | None, now: datetime) -> bool:
    """No projection yet, or its reconcileBy lease has run out."""
    return entitlement is None or bool(entitlement.reconcile_by and aware(entitlement.reconcile_by) <= now)


class CreditService:
    def __init__(self, db: AsyncSession, clock: Callable[[], datetime] = lambda: datetime.now(timezone.utc),
                 feature_key: str = CREDIT_FEATURE, rehydrator: EntitlementRehydrator | None = entitlement_rehydrator):
        self.db = db
        self.clock = clock
        self.feature_key = feature_key
        self.rehydrator = rehydrator

    def _within_quota(self, feature, counter, parent, user_id: str, key: str, amount: int, now) -> int:
        """What can still be held of `amount`; splits the parent's hold when it took the rest."""
        remaining = (feature.quota_limit or 0) - counter.used - counter.reserved
        if (remaining == 0 and parent and parent.status == "RESERVED" and parent.user_id == user_id
                and parent.feature_key == self.feature_key and parent.period_key == key):
            # Split the last hold. A lone credit goes to the draft.
            remaining = min(amount, (parent.amount + 1) // 2)
            parent.amount -= remaining
            counter.reserved -= remaining
        if remaining <= 0:
            if counter.used < (feature.quota_limit or 0):
                raise ProblemDetailException(409, "CREDITS_RESERVED", "Credits are held by another operation",
                                             retryable=True)
            raise ProblemDetailException(429, "QUOTA_EXCEEDED", "No AI credits left in this period",
                                         resets_at=period_end(feature, now).isoformat())
        # The last credits still allow a turn; the settle below never goes past the limit.
        return min(amount, remaining)

    async def reserve(self, user_id: str, reservation_id: str, amount: int, commit: bool = True,
                      hold_for: timedelta | None = None, parent_id: str | None = None) -> CreditReservation:
        """Hold up to one turn's cap; refuses once the period has nothing left.

        hold_for: how long the work may run before the sweeper frees the hold, when longer than a chat turn.
        """
        now = self.clock()
        feature = await self._entitled_feature(user_id, now)
        key = period_key(feature, now)
        # Lock reservation before counter, as settle does.
        parent = await self.db.get(CreditReservation, parent_id, with_for_update=True,
                                   populate_existing=True) if parent_id else None
        if self.db.get_bind().dialect.name == "postgresql":
            from sqlalchemy.dialects.postgresql import insert
            await self.db.execute(insert(CreditCounter).values(
                user_id=user_id, feature_key=self.feature_key, period_key=key, used=0, reserved=0
            ).on_conflict_do_nothing())
        counter = await self.db.get(CreditCounter, (user_id, self.feature_key, key),
                                    with_for_update=True, populate_existing=True)
        if counter is None:
            counter = CreditCounter(user_id=user_id, feature_key=self.feature_key, period_key=key, used=0, reserved=0)
            self.db.add(counter)
        if not feature.unlimited:
            amount = self._within_quota(feature, counter, parent, user_id, key, amount, now)
        counter.reserved += amount
        reservation = CreditReservation(id=reservation_id, user_id=user_id, feature_key=self.feature_key,
                                        period_key=key, amount=amount, status="RESERVED", created_at=now,
                                        expires_at=now + hold_for if hold_for else None)
        self.db.add(reservation)
        if commit:
            await self.db.commit()
        return reservation

    async def settle(self, reservation_id: str, credits: int, *, commit: bool = True, reviewed: bool = False) -> int:
        """Charge what the turn used (at most what was held) and free the rest. Returns the charge."""
        reservation = await self.db.get(CreditReservation, reservation_id, with_for_update=True, populate_existing=True)
        if reservation is None or reservation.status != ("REVIEW" if reviewed else "RESERVED"):
            return reservation.charged if reservation else 0
        counter = await self.db.get(
            CreditCounter, (reservation.user_id, reservation.feature_key, reservation.period_key), with_for_update=True,
            populate_existing=True
        )
        charge = max(0, min(credits, reservation.amount))
        counter.reserved -= reservation.amount
        counter.used += charge
        reservation.charged = charge
        reservation.status = "SETTLED" if charge else "RELEASED"
        reservation.settled_at = self.clock()
        if commit:
            await self.db.commit()
        return charge

    async def release_abandoned(self, older_than: timedelta, limit: int = 200) -> int:
        """Free holds of work that died with its process; its usage is unknown, so nothing is charged.

        A hold with its own expires_at waits for it; any other is abandoned once older than older_than.
        """
        now = self.clock()
        stale = (await self.db.scalars(
            select(CreditReservation)
            .where(CreditReservation.status == "RESERVED", or_(
                and_(CreditReservation.expires_at.is_(None), CreditReservation.created_at < now - older_than),
                CreditReservation.expires_at < now,
            ))
            .order_by(CreditReservation.user_id, CreditReservation.feature_key, CreditReservation.period_key)
            .limit(limit).with_for_update(skip_locked=True)
        )).all()
        for reservation in stale:
            await self.settle(reservation.id, 0, commit=False)
        await self.db.commit()
        return len(stale)

    async def ensure_draft_balance(self, user_id: str) -> None:
        balance = await self.remaining(user_id, include_reserved=True)
        if balance["unlimited"]:
            return
        remaining = (balance["limit"] or 0) - balance["used"]
        if remaining <= 0:
            raise ProblemDetailException(429, "QUOTA_EXCEEDED",
                                         f"No AI credits left in this period; they come back on {balance['resetsAt']}",
                                         resets_at=balance["resetsAt"])
        if remaining <= balance["reserved"]:
            raise ProblemDetailException(409, "CREDITS_RESERVED", "Credits are held by another operation",
                                         retryable=True)

    async def remaining(self, user_id: str, *, include_reserved: bool = False) -> dict:
        now = self.clock()
        feature = await self._entitled_feature(user_id, now)
        counter = await self.db.get(CreditCounter, (user_id, self.feature_key, period_key(feature, now)))
        used = counter.used if counter else 0
        return {"limit": None if feature.unlimited else feature.quota_limit, "used": used,
                **({"reserved": counter.reserved if counter else 0} if include_reserved else {}),
                "unlimited": feature.unlimited, "unit": feature.unit,
                "resetsAt": period_end(feature, now).isoformat()}

    async def _entitled_feature(self, user_id: str, now: datetime) -> UserFeature:
        entitlement = await self.db.get(UserEntitlement, user_id)
        if _stale(entitlement, now) and self.rehydrator and await self.rehydrator.rehydrate(self.db, user_id, now):
            entitlement = await self.db.get(UserEntitlement, user_id, populate_existing=True)
        if _stale(entitlement, now):
            raise ProblemDetailException(503, "ENTITLEMENT_PROJECTION_STALE",
                                         "Your plan details are being refreshed; try again shortly", retryable=True)
        if entitlement.access_status != "ACTIVE":
            # GRACE keeps reads but not metered use, as in the v1 billing policy.
            raise ProblemDetailException(403, "FEATURE_NOT_ENTITLED", "AI credits are not available on this account")
        # populate_existing: a rehydration above may have replaced the rows in a session of its own
        feature = await self.db.scalar(select(UserFeature).where(
            UserFeature.user_id == user_id, UserFeature.feature_key == self.feature_key
        ).execution_options(populate_existing=True))
        if (
            feature is None
            or feature.value_type != "QUOTA"
            or (feature.effective_until and aware(feature.effective_until) <= now)
            or (not feature.unlimited and not feature.quota_limit)
        ):
            raise ProblemDetailException(403, "FEATURE_NOT_ENTITLED", "AI credits are not included in this plan")
        return feature
