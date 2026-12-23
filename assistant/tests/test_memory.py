import unittest
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest import mock

from tests import support


class CheckTextTest(unittest.TestCase):
    def test_contact_and_card_details_are_refused(self):
        from app.core.problem import ProblemDetailException
        from app.memory.service import check_text

        for text in ("mail mình là an@example.com", "gọi 0912 345 678 nhé", "thẻ 4111 1111 1111 1111"):
            with self.subTest(text=text), self.assertRaises(ProblemDetailException) as raised:
                check_text(text)
            self.assertEqual(raised.exception.code, "MEMORY_SENSITIVE")

    def test_plain_goal_passes_trimmed(self):
        from app.memory.service import check_text

        self.assertEqual(check_text("  Muốn làm backend   Java trong 6 tháng "), "Muốn làm backend Java trong 6 tháng")


class MemoryServiceTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def run_service(self, call):
        from app.memory.service import MemoryService

        async with self.sessions() as db:
            return await call(MemoryService(db))

    async def test_saving_needs_consent_and_is_once_per_action(self):
        from app.core.problem import ProblemDetailException
        from app.memory.service import MemoryKind

        with self.assertRaises(ProblemDetailException) as raised:
            await self.run_service(lambda s: s.save_approved("u1", MemoryKind.GOAL, "Học Java", "a1"))
        self.assertEqual(raised.exception.code, "MEMORY_CONSENT_REQUIRED")
        await self.run_service(lambda s: s.grant("u1"))
        first = await self.run_service(lambda s: s.save_approved("u1", MemoryKind.GOAL, "Học Java", "a1"))
        again = await self.run_service(lambda s: s.save_approved("u1", MemoryKind.GOAL, "Học Java", "a1"))
        self.assertEqual(first.id, again.id)
        self.assertEqual(len(await self.run_service(lambda s: s.list("u1"))), 1)

    async def test_withdrawing_consent_deletes_every_memory(self):
        from app.memory.service import MemoryKind

        await self.run_service(lambda s: s.grant("u1"))
        await self.run_service(lambda s: s.save_approved("u1", MemoryKind.GOAL, "Học Java", "a1"))
        await self.run_service(lambda s: s.save_approved("u1", MemoryKind.PREFERENCE, "Học buổi tối", "a2"))
        self.assertEqual(await self.run_service(lambda s: s.revoke("u1")), 2)
        self.assertEqual(await self.run_service(lambda s: s.list("u1")), [])
        self.assertFalse(await self.run_service(lambda s: s.consented("u1")))

    async def test_prompt_gets_nothing_without_consent_and_marks_use(self):
        from app.memory.entities import LearnerMemory

        stamp = datetime(2025, 1, 1, tzinfo=timezone.utc)
        async with self.sessions() as db:
            db.add(LearnerMemory(id="m1", user_id="u1", kind="GOAL", text="Học Java", created_at=stamp, updated_at=stamp,
                                 last_used_at=stamp))
            await db.commit()
        self.assertEqual(await self.run_service(lambda s: s.for_prompt("u1")), [])
        await self.run_service(lambda s: s.grant("u1"))

        async def prompt_and_commit(service):
            rows = await service.for_prompt("u1")
            await service.db.commit()
            return rows

        self.assertEqual([m.id for m in await self.run_service(prompt_and_commit)], ["m1"])
        async with self.sessions() as db:
            used = (await db.get(LearnerMemory, "m1")).last_used_at
        self.assertGreater(used.replace(tzinfo=timezone.utc), stamp)

    async def test_twelve_months_unused_is_purged(self):
        from app.memory.entities import LearnerMemory

        at = datetime(2026, 10, 8, tzinfo=timezone.utc)
        async with self.sessions() as db:
            for memory_id, used in (("old", at - timedelta(days=366)), ("recent", at - timedelta(days=364))):
                db.add(LearnerMemory(id=memory_id, user_id="u1", kind="GOAL", text=memory_id, created_at=used,
                                     updated_at=used, last_used_at=used))
            await db.commit()
        self.assertEqual(await self.run_service(lambda s: s.purge_stale(at)), 1)
        self.assertEqual([m.id for m in await self.run_service(lambda s: s.list("u1"))], ["recent"])

    async def test_another_learner_cannot_edit_or_delete(self):
        from app.core.problem import ProblemDetailException
        from app.memory.service import MemoryKind

        await self.run_service(lambda s: s.grant("u1"))
        memory = await self.run_service(lambda s: s.save_approved("u1", MemoryKind.GOAL, "Học Java", "a1"))
        for call in (lambda s: s.edit(memory.id, "u2", "x", None), lambda s: s.remove(memory.id, "u2")):
            with self.assertRaises(ProblemDetailException) as raised:
                await self.run_service(call)
            self.assertEqual(raised.exception.status, 404)


class MemorySaveActionTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        import app.capabilities  # noqa: F401  registers memory.save

        self.sessions = await support.memory_store(self)

    async def propose(self, payload):
        from app.actions.service import ActionService

        async with self.sessions() as db:
            return await ActionService(db).propose(
                type_id="memory.save", payload=payload, actor=support.user("u1"), persona="learner",
                capability_id="learner.memory", allowed_types=frozenset({"memory.save"}), session_id="s1")

    async def test_sensitive_text_is_refused_at_proposal(self):
        with self.assertRaises(ValueError):
            await self.propose({"kind": "BACKGROUND", "text": "email an@example.com"})

    async def test_approved_memory_is_saved_for_the_proposer_even_if_payload_is_edited(self):
        from app.actions.types import action_types
        from app.memory.service import MemoryService

        async with self.sessions() as db:
            await MemoryService(db).grant("u1")
        action = await self.propose({"kind": "GOAL", "text": "Học Java"})
        save = action_types.get("memory.save")
        payload = save.payload_model.model_validate(action.payload)
        with mock.patch("app.core.database.SessionLocal", self.sessions):
            result = await save.execute(payload, action.idempotency_key, "token", None)
            again = await save.execute(payload, action.idempotency_key, "token", None)
        self.assertEqual(result["memoryId"], again["memoryId"])
        async with self.sessions() as db:
            self.assertEqual([m.text for m in await MemoryService(db).list("u1")], ["Học Java"])

    async def test_a_proposal_older_than_the_consent_is_not_saved(self):
        from app.actions.types import action_types
        from app.memory.service import MemoryService
        from app.tools.http import ToolHttpError

        action = await self.propose({"kind": "GOAL", "text": "Học Java"})
        async with self.sessions() as db:
            await MemoryService(db).grant("u1")
        save = action_types.get("memory.save")
        with mock.patch("app.core.database.SessionLocal", self.sessions), self.assertRaises(ToolHttpError) as raised:
            await save.execute(save.payload_model.model_validate(action.payload), action.idempotency_key, "t", None)
        self.assertEqual(raised.exception.code, "MEMORY_CONSENT_REQUIRED")

    async def test_without_consent_the_execution_fails_without_retry(self):
        from app.actions.types import action_types
        from app.tools.http import ToolHttpError

        action = await self.propose({"kind": "GOAL", "text": "Học Java"})
        save = action_types.get("memory.save")
        with mock.patch("app.core.database.SessionLocal", self.sessions), self.assertRaises(ToolHttpError) as raised:
            await save.execute(save.payload_model.model_validate(action.payload), action.idempotency_key, "t", None)
        self.assertEqual((raised.exception.code, raised.exception.retryable), ("MEMORY_CONSENT_REQUIRED", False))


class RememberToolTest(unittest.IsolatedAsyncioTestCase):
    async def test_memory_off_proposes_nothing(self):
        from app.agent.runtime import remember

        called = []

        async def propose(kind, text):
            called.append((kind, text))
            return {}

        ctx = SimpleNamespace(deps=SimpleNamespace(memory_enabled=False, propose_memory=propose))
        self.assertIn("Memory is off", await remember(ctx, "goal", "Học Java"))
        self.assertEqual(called, [])


if __name__ == "__main__":
    unittest.main()
