"""Background suggestions: one row per event, a gate before any model call, then one run charged one quota unit."""

import hashlib
import json
import math
import uuid
from collections.abc import Callable
from datetime import datetime, timedelta, timezone

import anyio
from pydantic_ai.models import Model
from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.billing.credits import CreditService, credits_for
from app.billing.entities import CreditReservation, UserFeature
from app.core.business_time import BUSINESS_ZONE
from app.core.config import settings
from app.core.metrics import SUGGESTIONS
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.llm.gateway import ModelTier, model_for
from app.models.service import AUTO, ModelCatalog
from app.suggestions.entities import AiAutomationSetting, AiSuggestion
from app.suggestions.kinds import KINDS, Kind, SkipSuggestion, Subject


# rows that count against the anti-spam and daily limits: made or being made
LIVE = ("PENDING", "READY")
Clock = Callable[[], datetime]


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _day_start(now: datetime) -> datetime:
    instant = now if now.tzinfo else now.replace(tzinfo=timezone.utc)
    return instant.astimezone(BUSINESS_ZONE).replace(hour=0, minute=0, second=0, microsecond=0).astimezone(timezone.utc)


def subject_of(row: AiSuggestion) -> Subject:
    return Subject(row.subject_type, row.subject_id, row.course_id, row.actor_id, row.scope_id)


def input_hash(inputs) -> str:
    # Course excerpts can be re-ranked independently of edits to the question.
    data = inputs.data.get("question", inputs.data.get("snapshot", inputs.data))
    raw = json.dumps([inputs.owner_id, data], sort_keys=True, separators=(",", ":"), default=str)
    return hashlib.sha256(raw.encode()).hexdigest()


async def record(sessions: async_sessionmaker[AsyncSession], kind: Kind, payload: dict, event_id: str,
                 clock: Clock = _utc_now) -> AiSuggestion | None:
    """The PENDING row of this event; None for a duplicate whose run has already started or ended."""
    subject = kind.subject(payload)
    async with sessions() as db:
        existing = await db.scalar(select(AiSuggestion).where(AiSuggestion.source_event_id == event_id, AiSuggestion.kind == kind.id))
        if existing is not None:
            # a redelivery after the commit but before the enqueue: enqueue again, the workflow id joins the first
            return existing if existing.kind == kind.id and existing.status == "PENDING" else None
        now = clock()
        row = AiSuggestion(
            id=str(uuid.uuid4()), kind=kind.id, subject_type=subject.subject_type, subject_id=subject.subject_id,
            course_id=subject.course_id, scope_id=subject.scope_id, actor_id=subject.actor_id, status="PENDING",
            source_event_id=event_id, credits=0, created_at=now, updated_at=now,
        )
        db.add(row)
        try:
            await db.commit()
        except IntegrityError:
            await db.rollback()
            winner = await db.scalar(select(AiSuggestion).where(AiSuggestion.source_event_id == event_id, AiSuggestion.kind == kind.id))
            if winner is None:
                raise
            return winner if winner.kind == kind.id and winner.status == "PENDING" else None
        return row


async def _count(db: AsyncSession, row: AiSuggestion, *conditions) -> int:
    return await db.scalar(select(func.count()).select_from(AiSuggestion).where(
        AiSuggestion.kind == row.kind, AiSuggestion.id != row.id, AiSuggestion.status.in_(LIVE), *conditions)) or 0


async def switch_on(db: AsyncSession, kind: Kind, row: AiSuggestion) -> bool:
    if kind.setting_scope is None:
        return True
    scope_id = row.course_id if kind.setting_scope == "COURSE" else row.scope_id
    setting = await db.get(AiAutomationSetting, (kind.setting_scope, scope_id or "", kind.id))
    return kind.default_on if setting is None else setting.enabled


async def _blocked(db: AsyncSession, kind: Kind, row: AiSuggestion, now: datetime) -> str | None:
    """Why this suggestion must not be made, checked before anything is read or held."""
    if kind.capability_id in await GovernanceService(db).disabled_ids():
        return "DISABLED"
    if not await switch_on(db, kind, row):
        return "SWITCHED_OFF"
    day = _day_start(now)
    if await _count(db, row, AiSuggestion.subject_id == row.subject_id) >= kind.max_per_subject:
        return "SPAM_SUBJECT"
    if kind.max_per_course_day is not None and await _count(
            db, row, AiSuggestion.course_id == row.course_id, AiSuggestion.created_at >= day) >= kind.max_per_course_day:
        return "SPAM_COURSE"
    if kind.max_per_actor_day is not None and row.actor_id and await _count(
            db, row, AiSuggestion.actor_id == row.actor_id, AiSuggestion.created_at >= day) >= kind.max_per_actor_day:
        return "SPAM_ACTOR"
    spent = await db.scalar(select(func.coalesce(func.sum(AiSuggestion.credits), 0))
                            .where(AiSuggestion.created_at >= day)) or 0
    if spent >= settings.SUGGESTION_DAILY_CREDIT_BUDGET:
        return "BUDGET"
    return None


async def _over_daily_share(db: AsyncSession, kind: Kind, row: AiSuggestion, now: datetime) -> bool:
    """One owner spends at most SUGGESTION_DAILY_SHARE of a monthly quota in one Vietnam calendar day."""
    feature = await db.get(UserFeature, (row.owner_user_id, kind.quota_key))
    if feature is None or feature.unlimited or not feature.quota_limit:
        return False
    cap = max(1, math.ceil(feature.quota_limit * settings.SUGGESTION_DAILY_SHARE))
    made = await _count(db, row, AiSuggestion.owner_user_id == row.owner_user_id,
                        AiSuggestion.created_at >= _day_start(now))
    return made >= cap


async def _skip(sessions: async_sessionmaker[AsyncSession], suggestion_id: str, reason: str, clock: Clock) -> None:
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id, with_for_update=True)
        if row is None or row.status != "PENDING":
            return
        row.status, row.skip_reason, row.updated_at = "SKIPPED", reason, clock()
        await db.commit()
    SUGGESTIONS.labels(row.kind, "skipped").inc()


async def _active_hold(db: AsyncSession, key: str, clock: Clock) -> bool:
    hold = await db.get(CreditReservation, key, with_for_update=True, populate_existing=True)
    if hold is None:
        return False
    expiry = hold.expires_at
    if expiry and expiry.tzinfo is None:
        expiry = expiry.replace(tzinfo=timezone.utc)
    if hold.status != "RESERVED" or (expiry and expiry <= clock()):
        raise ProblemDetailException(409, "RESERVATION_EXPIRED", "Suggestion hold is no longer active")
    return True


async def prepare(sessions: async_sessionmaker[AsyncSession], suggestion_id: str, clock: Clock = _utc_now) -> str | None:
    """Gate, read the inputs, and hold one quota unit of the owner; the hold's id, or None when skipped."""
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id)
        if row is None or row.status != "PENDING":
            return None
        reservation = str(uuid.uuid5(uuid.NAMESPACE_URL, f"cinx:suggestion:{row.id}"))
        # a retried step whose hold was committed carries on with it
        if await _active_hold(db, reservation, clock):
            return reservation
        kind = KINDS[row.kind]
        reason = await _blocked(db, kind, row, clock())
        subject = subject_of(row)
    if reason:
        await _skip(sessions, suggestion_id, reason, clock)
        return None
    try:
        inputs = await kind.read(subject)
    except SkipSuggestion as exc:
        await _skip(sessions, suggestion_id, exc.reason, clock)
        return None
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id, with_for_update=True)
        if row is None or row.status != "PENDING":
            return None
        if await _active_hold(db, reservation, clock):
            return reservation
        row.owner_user_id = inputs.owner_id
        row.input_hash = input_hash(inputs)
        if await _over_daily_share(db, kind, row, clock()):
            reason = "DAILY_SHARE"
        else:
            try:
                await CreditService(db, clock=clock, feature_key=kind.quota_key).reserve(
                    inputs.owner_id, reservation, 1, commit=False,
                    hold_for=timedelta(seconds=2 * settings.SUGGESTION_DEADLINE_SECONDS))
            except ProblemDetailException as exc:
                if exc.retryable:
                    raise
                # QUOTA_EXCEEDED once the month is spent; FEATURE_NOT_ENTITLED when the plan has none (grading on Free)
                reason = "QUOTA" if exc.code == "QUOTA_EXCEEDED" else "NOT_IN_PLAN"
        if reason:
            row.status, row.skip_reason, row.updated_at = "SKIPPED", reason, clock()
        await db.commit()
    if reason:
        SUGGESTIONS.labels(kind.id, "skipped").inc()
        return None
    return reservation


async def produce(sessions: async_sessionmaker[AsyncSession], suggestion_id: str, reservation: str,
                  model_resolver: Callable[[ModelTier], Model] = model_for, clock: Clock = _utc_now) -> str:
    """Read the inputs again (nothing a learner wrote is kept in the workflow), make the suggestion, charge one unit."""
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id)
        if row.status != "PENDING":
            return row.status.lower()
        if not await _active_hold(db, reservation, clock):
            raise ProblemDetailException(409, "RESERVATION_MISSING", "Missing suggestion hold")
        kind = KINDS[row.kind]
        subject = subject_of(row)
    try:
        inputs = await kind.read(subject)
    except SkipSuggestion as exc:
        await release(sessions, suggestion_id, reservation, None, clock, skip_reason=exc.reason)
        return "skipped"
    async with sessions() as db:
        reason = "INPUT_CHANGED" if row.input_hash and input_hash(inputs) != row.input_hash else await _blocked(db, kind, row, clock())
        if inputs.owner_id != row.owner_user_id:
            reason = "OWNER_CHANGED"
        if reason:
            await release(sessions, suggestion_id, reservation, None, clock, skip_reason=reason)
            return "skipped"
        # background work nobody started by hand: always the platform's auto model, never a user's own key
        resolved = await ModelCatalog(db).resolve(row.owner_user_id, AUTO, ModelTier.DEFAULT, model_resolver)
    model = resolved.model
    with anyio.fail_after(settings.SUGGESTION_DEADLINE_SECONDS):
        output, usage = await kind.produce(inputs, model)
    try:
        current = await kind.read(subject)
        if input_hash(current) != input_hash(inputs):
            raise SkipSuggestion("INPUT_CHANGED")
    except SkipSuggestion as exc:
        await release(sessions, suggestion_id, reservation, None, clock, skip_reason=exc.reason)
        return "skipped"
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id, with_for_update=True)
        if row.status != "PENDING":
            return row.status.lower()
        if not await _active_hold(db, reservation, clock):
            raise ProblemDetailException(409, "RESERVATION_MISSING", "Missing suggestion hold")
        charged = await CreditService(db, clock=clock, feature_key=kind.quota_key).settle(reservation, 1, commit=False)
        if charged != 1:
            raise ProblemDetailException(409, "RESERVATION_INVALID", "Suggestion quota was not settled")
        row.status, row.payload, row.model = "READY", output.model_dump(mode="json"), resolved.name
        row.credits = credits_for(resolved.name, usage.input_tokens, usage.output_tokens, resolved.weights)
        row.updated_at = clock()
        await db.commit()
    SUGGESTIONS.labels(kind.id, "ready").inc()
    return "ready"


async def release(sessions: async_sessionmaker[AsyncSession], suggestion_id: str, reservation: str | None,
                  error: str | None, clock: Clock = _utc_now, skip_reason: str | None = None) -> None:
    """A run that made nothing: the hold is freed uncharged and the row says why."""
    async with sessions() as db:
        row = await db.get(AiSuggestion, suggestion_id, with_for_update=True)
        if row is None or row.status != "PENDING":
            return
        if skip_reason:
            row.status, row.skip_reason = "SKIPPED", skip_reason
        else:
            row.status, row.error = "FAILED", error
        row.updated_at = clock()
        if reservation:
            await CreditService(db, clock=clock, feature_key=KINDS[row.kind].quota_key).settle(reservation, 0, commit=False)
        await db.commit()
    SUGGESTIONS.labels(row.kind, "skipped" if skip_reason else "failed").inc()
