"""Turns run in their own task, apart from the request that started them: a client that leaves only stops listening.

Every event goes to `agent_turn_event` in order, so the stream the client reads, and any later resume, is a tail
of that log. A process that stops takes its running turns with it: they end as INTERRUPTED on the next start
(the learner's token is held in memory only, so nothing can carry them on).
"""

import asyncio
import logging
import time
from collections.abc import AsyncIterator
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.core.config import settings
from app.core.problem import problem_detail_body
from app.security.auth import RequestUser
from app.sessions.chat import CHAT_INSTANCE, ChatService, PreparedTurn
from app.sessions.entities import AgentTurn, AgentTurnEvent


logger = logging.getLogger(__name__)

TERMINAL_EVENTS = frozenset({"done", "error"})
# how long a tail sleeps when nothing woke it: another worker's turn is only seen by polling
POLL_SECONDS = 0.5


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


class TurnRunner:
    def __init__(self, session_factory: async_sessionmaker[AsyncSession], chat: ChatService):
        self.session_factory = session_factory
        self.chat = chat
        self._tasks: dict[str, asyncio.Task] = {}
        self._signals: dict[str, asyncio.Event] = {}
        self._cancelled: set[str] = set()

    def start(self, user: RequestUser, prepared: PreparedTurn) -> None:
        """Run the turn in the background; the caller tails its log."""
        task = asyncio.create_task(self._run(user, prepared), name=f"turn-{prepared.turn_id}")
        self._tasks[prepared.turn_id] = task
        task.add_done_callback(lambda _: self._tasks.pop(prepared.turn_id, None))

    def running(self, turn_id: str) -> bool:
        return turn_id in self._tasks

    def cancel(self, turn_id: str) -> bool:
        """Stop a turn this process runs; False when it is not running here."""
        task = self._tasks.get(turn_id)
        if task is None:
            return False
        self._cancelled.add(turn_id)
        task.cancel()
        return True

    async def tail(self, turn_id: str, after: int = -1) -> AsyncIterator[dict[str, Any]]:
        """The turn's events after `after`, then new ones as they come, until done or error."""
        while True:
            async with self.session_factory() as db:
                # status first: a turn seen ended has its last event committed with it, so the rows below hold it
                status = await db.scalar(select(AgentTurn.status).where(AgentTurn.id == turn_id))
                rows = (await db.scalars(
                    select(AgentTurnEvent)
                    .where(AgentTurnEvent.turn_id == turn_id, AgentTurnEvent.seq > after)
                    .order_by(AgentTurnEvent.seq)
                )).all()
            for row in rows:
                after = row.seq
                yield {"event": row.event, "data": row.data, "id": row.seq}
                if row.event in TERMINAL_EVENTS:
                    return
            if rows:
                continue
            # ended without a terminal event in the log (a turn stored before the log existed): nothing more comes
            if status != "RUNNING":
                return
            await self._wait(turn_id)

    async def sweep(self) -> int:
        """At start: turns left RUNNING by a stopped process end as INTERRUPTED, with an error event to resume into."""
        async with self.session_factory() as db:
            turns = (await db.scalars(select(AgentTurn).where(AgentTurn.status == "RUNNING"))).all()
            for turn in turns:
                if turn.id in self._tasks:
                    continue
                await self.end(db, turn, "INTERRUPTED", "The assistant restarted before it finished", True)
            await db.commit()
        if turns:
            logger.warning("Marked %d running turns INTERRUPTED at start", len(turns))
        return len(turns)

    async def shutdown(self) -> None:
        tasks = list(self._tasks.values())
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)

    async def _run(self, user: RequestUser, prepared: PreparedTurn) -> None:
        try:
            await self._stream(user, prepared)
        except asyncio.CancelledError:
            # stopped before the stream began (opening the session, clearing an earlier log): end the turn here
            await self._end_if_running(prepared.turn_id)
            raise
        finally:
            self._cancelled.discard(prepared.turn_id)

    async def _end_if_running(self, turn_id: str) -> None:
        code = "CANCELLED" if turn_id in self._cancelled else "INTERRUPTED"
        detail = "Stopped by the learner" if code == "CANCELLED" else "The assistant stopped before it finished"
        async with self.session_factory() as db:
            turn = await db.get(AgentTurn, turn_id)
            if turn is not None and turn.status == "RUNNING":
                await self.end(db, turn, code, detail, code == "INTERRUPTED")
                await db.commit()
        self._notify(turn_id)

    async def _stream(self, user: RequestUser, prepared: PreparedTurn) -> None:
        seq = 0
        text: list[str] = []
        flushed = time.monotonic()
        async with self.session_factory() as db:
            # a failed turn retried under the same key runs again: its earlier attempt's log goes
            await db.execute(delete(AgentTurnEvent).where(AgentTurnEvent.turn_id == prepared.turn_id))
            await db.commit()

            async def write(event: dict[str, Any]) -> None:
                nonlocal seq
                db.add(AgentTurnEvent(turn_id=prepared.turn_id, seq=seq, event=event["event"], data=event["data"],
                                      created_at=utcnow()))
                await db.commit()
                seq += 1
                self._notify(prepared.turn_id)

            async def flush_text() -> None:
                nonlocal flushed
                if text:
                    delta = "".join(text)
                    text.clear()
                    await write({"event": "text_delta", "data": {"delta": delta}})
                flushed = time.monotonic()

            try:
                async for event in self.chat.stream(user, prepared):
                    if event["event"] == "text_delta":
                        text.append(event["data"].get("delta", ""))
                        if (time.monotonic() - flushed) * 1000 >= settings.AGENT_EVENT_FLUSH_MS:
                            await flush_text()
                        continue
                    if event["event"] == "text_reset":
                        text.clear()
                    else:
                        await flush_text()
                    await write(event)
            except asyncio.CancelledError:
                await db.rollback()
                code = "CANCELLED" if prepared.turn_id in self._cancelled else "INTERRUPTED"
                turn = await db.get(AgentTurn, prepared.turn_id)
                if turn is not None and turn.status == "RUNNING":
                    detail = "Stopped by the learner" if code == "CANCELLED" else "The assistant stopped before it finished"
                    await self.end(db, turn, code, detail, code == "INTERRUPTED", seq)
                    await db.commit()
                    self._notify(prepared.turn_id)
                raise
            except Exception:
                logger.exception("Turn %s failed outside the agent run", prepared.turn_id)
                await db.rollback()
                turn = await db.get(AgentTurn, prepared.turn_id)
                if turn is not None and turn.status == "RUNNING":
                    await self.end(db, turn, "INTERNAL_ERROR", "An unexpected error occurred", False, seq)
                    await db.commit()
                    self._notify(prepared.turn_id)
            finally:
                self._cancelled.discard(prepared.turn_id)

    async def end(self, db: AsyncSession, turn: AgentTurn, code: str, detail: str, retryable: bool,
                   seq: int | None = None) -> None:
        """Mark a turn failed and log its error event; the caller commits."""
        turn.status = "FAILED"
        turn.error_code = code
        turn.finished_at = utcnow()
        if seq is None:
            last = await db.scalar(select(func.max(AgentTurnEvent.seq)).where(AgentTurnEvent.turn_id == turn.id))
            seq = (last + 1) if last is not None else 0
        status = 409 if code == "CANCELLED" else 503
        db.add(AgentTurnEvent(turn_id=turn.id, seq=seq, event="error",
                              data=problem_detail_body(status, code, detail, CHAT_INSTANCE, retryable), created_at=utcnow()))

    def _notify(self, turn_id: str) -> None:
        signal = self._signals.pop(turn_id, None)
        if signal is not None:
            signal.set()

    async def _wait(self, turn_id: str) -> None:
        signal = self._signals.setdefault(turn_id, asyncio.Event())
        try:
            await asyncio.wait_for(signal.wait(), POLL_SECONDS)
        except TimeoutError:
            pass
