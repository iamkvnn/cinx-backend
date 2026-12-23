"""What the assistant remembers about a learner: only what they approved, only while they consent."""

# MemoryService.list would shadow the built-in in its own annotations on Python 3.12
from __future__ import annotations

import re
import uuid
from datetime import datetime, timedelta, timezone
from enum import Enum

from sqlalchemy import delete, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.actions.entities import PendingAction
from app.core.problem import ProblemDetailException
from app.sessions.privacy import invalidate_context
from app.memory.entities import LearnerMemory, MemoryConsent


class MemoryKind(str, Enum):
    GOAL = "GOAL"
    PREFERENCE = "PREFERENCE"
    BACKGROUND = "BACKGROUND"


MAX_TEXT = 300
MAX_PER_USER = 50
# at most this many go into a turn's prompt, newest use first
PROMPT_LIMIT = 20
RETENTION = timedelta(days=365)

# contact and payment details are never remembered, whatever the learner approved
_SENSITIVE = [
    re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+"),
    re.compile(r"(?<!\d)(?:\+?84|0)(?:[\s.-]?\d){8,10}(?!\d)"),
    re.compile(r"(?<!\d)(?:\d[\s-]?){13,19}(?!\d)"),
]


def now() -> datetime:
    return datetime.now(timezone.utc)


def check_text(text: str) -> str:
    """Trimmed text, or a 400 for empty, too long, or holding contact or card details."""
    clean = " ".join((text or "").split())
    if not clean or len(clean) > MAX_TEXT:
        raise ProblemDetailException(400, "VALIDATION_FAILED", f"A memory is 1 to {MAX_TEXT} characters")
    if any(pattern.search(clean) for pattern in _SENSITIVE):
        raise ProblemDetailException(400, "MEMORY_SENSITIVE", "Contact or payment details are never remembered")
    return clean


class MemoryService:
    def __init__(self, db: AsyncSession):
        self.db = db

    async def consented(self, user_id: str) -> bool:
        return await self.db.get(MemoryConsent, user_id) is not None

    async def grant(self, user_id: str) -> MemoryConsent:
        consent = await self.db.get(MemoryConsent, user_id)
        if consent is None:
            consent = MemoryConsent(user_id=user_id, granted_at=now())
            self.db.add(consent)
            await self.db.commit()
        return consent

    async def revoke(self, user_id: str) -> int:
        """Withdrawing consent deletes every memory with it; returns how many."""
        await self.db.get(MemoryConsent, user_id, with_for_update=True)
        await invalidate_context(self.db, learner=user_id)
        deleted = (await self.db.execute(delete(LearnerMemory).where(LearnerMemory.user_id == user_id))).rowcount
        await self.db.execute(update(PendingAction).where(
            PendingAction.actor_user_id == user_id, PendingAction.type == "memory.save",
            PendingAction.status == "PENDING"
        ).values(status="EXPIRED", error_code="MEMORY_CONSENT_REQUIRED"))
        await self.db.execute(delete(MemoryConsent).where(MemoryConsent.user_id == user_id))
        await self.db.commit()
        return deleted or 0

    async def list(self, user_id: str) -> list[LearnerMemory]:
        rows = await self.db.scalars(
            select(LearnerMemory).where(LearnerMemory.user_id == user_id).order_by(LearnerMemory.created_at.desc()))
        return list(rows.all())

    async def save_approved(self, user_id: str, kind: MemoryKind, text: str, action_id: str, proposed_at: datetime | None = None) -> LearnerMemory:
        """Carries out an approved memory.save; a second call for the same action returns the first memory."""
        existing = await self.db.scalar(select(LearnerMemory).where(LearnerMemory.source_action_id == action_id))
        if existing is not None:
            return existing
        consent = await self.db.get(MemoryConsent, user_id, with_for_update=True, populate_existing=True)
        if not consent or (proposed_at and proposed_at < consent.granted_at):
            raise ProblemDetailException(409, "MEMORY_CONSENT_REQUIRED", "Memory is turned off for this account")
        count = len(await self.list(user_id))
        if count >= MAX_PER_USER:
            raise ProblemDetailException(409, "MEMORY_LIMIT_REACHED", f"At most {MAX_PER_USER} memories; delete one first")
        stamp = now()
        memory = LearnerMemory(id=str(uuid.uuid4()), user_id=user_id, kind=kind.value, text=check_text(text),
                               source_action_id=action_id, created_at=stamp, updated_at=stamp, last_used_at=stamp)
        self.db.add(memory)
        await self.db.commit()
        return memory

    async def edit(self, memory_id: str, user_id: str, text: str | None, kind: MemoryKind | None) -> LearnerMemory:
        memory = await self._own(memory_id, user_id)
        if text is not None:
            memory.text = check_text(text)
        if kind is not None:
            memory.kind = kind.value
        memory.updated_at = now()
        await invalidate_context(self.db, learner=user_id)
        await self.db.commit()
        return memory

    async def remove(self, memory_id: str, user_id: str) -> None:
        await self.db.delete(await self._own(memory_id, user_id))
        await invalidate_context(self.db, learner=user_id)
        await self.db.commit()

    async def remove_all(self, user_id: str) -> int:
        await invalidate_context(self.db, learner=user_id)
        deleted = (await self.db.execute(delete(LearnerMemory).where(LearnerMemory.user_id == user_id))).rowcount
        await self.db.commit()
        return deleted or 0

    async def for_prompt(self, user_id: str) -> list[LearnerMemory]:
        """The memories a turn may use, marked as used; none without consent."""
        if not await self.consented(user_id):
            return []
        rows = list((await self.db.scalars(select(LearnerMemory).where(LearnerMemory.user_id == user_id)
                                           .order_by(LearnerMemory.last_used_at.desc()).limit(PROMPT_LIMIT))).all())
        if rows:
            await self.db.execute(update(LearnerMemory).where(LearnerMemory.id.in_([m.id for m in rows]))
                                  .values(last_used_at=now()))
        return rows

    async def purge_stale(self, at: datetime | None = None) -> int:
        """Twelve months without being used in a turn and a memory is deleted."""
        cutoff = (at or now()) - RETENTION
        users = (await self.db.scalars(select(LearnerMemory.user_id).where(
            LearnerMemory.last_used_at < cutoff).distinct())).all()
        for user_id in users:
            await invalidate_context(self.db, learner=user_id)
        deleted = (await self.db.execute(delete(LearnerMemory).where(LearnerMemory.last_used_at < cutoff))).rowcount
        await self.db.commit()
        return deleted or 0

    async def _own(self, memory_id: str, user_id: str) -> LearnerMemory:
        memory = await self.db.get(LearnerMemory, memory_id)
        if memory is None or memory.user_id != user_id:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Memory not found")
        return memory
