"""`ChatService._cards` reads the cards of the recent earlier turns only, newest card of an id winning."""

import unittest
import uuid
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

from tests import support

from app.core.config import settings
from app.sessions.chat import ChatService
from app.sessions.entities import AgentSession, AgentTurn


class ChatCardsTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.base = datetime.now(timezone.utc) - timedelta(hours=1)

    async def seed(self, count: int) -> None:
        async with self.sessions() as db:
            db.add(AgentSession(id="s1", user_id="u1", persona="instructor", placement="home",
                                created_at=self.base, updated_at=self.base))
            await db.flush()
            for i in range(count):
                events = [{"event": "question", "data": {"id": f"q{i}", "question": "?"}},
                          {"event": "text_delta", "data": {"delta": "x"}}]
                db.add(AgentTurn(id=f"t{i}", session_id="s1", idempotency_key=str(uuid.uuid4()), status="COMPLETED",
                                 user_message="m", events=events, created_at=self.base + timedelta(seconds=i)))
            await db.commit()

    async def cards(self, turn_id: str = "current") -> dict:
        prepared = SimpleNamespace(session_id="s1", turn_id=turn_id)
        async with self.sessions() as db:
            return await ChatService(self.sessions)._cards(db, prepared, "question")

    async def test_only_the_latest_turns_are_read(self):
        lookback = settings.AGENT_HISTORY_MESSAGES // 2
        await self.seed(lookback + 5)
        found = await self.cards()
        self.assertEqual(len(found), lookback)
        self.assertIn(f"q{lookback + 4}", found)
        self.assertNotIn("q0", found)

    async def test_the_running_turn_is_left_out_and_other_events_ignored(self):
        await self.seed(3)
        found = await self.cards("t2")
        self.assertEqual(set(found), {"q0", "q1"})


if __name__ == "__main__":
    unittest.main()
