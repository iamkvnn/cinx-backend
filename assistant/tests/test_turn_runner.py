"""A turn runs apart from its request: every event logged in order, a tail that resumes, cancel, and the start sweep."""

import asyncio
import unittest
import uuid
from datetime import datetime, timezone
from types import SimpleNamespace

from tests import support


class ScriptedChat:
    """Stands in for ChatService.stream: yields the given events, waiting on `gate` before the ones after "pause"."""

    def __init__(self, events, gate: asyncio.Event | None = None):
        self.events = events
        self.gate = gate

    async def stream(self, user, prepared):
        for event in self.events:
            if event == "pause":
                await self.gate.wait()
                continue
            await asyncio.sleep(0)
            yield event


def ev(kind, **data):
    return {"event": kind, "data": data}


class TurnRunnerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.file_store(self)
        self.user = support.user("u1")

    async def running_turn(self) -> str:
        from app.sessions.entities import AgentSession, AgentTurn

        now = datetime.now(timezone.utc)
        session_id, turn_id = str(uuid.uuid4()), str(uuid.uuid4())
        async with self.sessions() as db:
            db.add(AgentSession(id=session_id, user_id="u1", persona="learner", placement="home", created_at=now, updated_at=now))
            await db.flush()
            db.add(AgentTurn(id=turn_id, session_id=session_id, idempotency_key=turn_id, status="RUNNING",
                             user_message="hi", created_at=now))
            await db.commit()
        return turn_id

    def runner(self, chat):
        from app.sessions.runner import TurnRunner

        return TurnRunner(self.sessions, chat)

    async def collect(self, runner, turn_id, after=-1):
        return [event async for event in runner.tail(turn_id, after)]

    async def test_events_are_logged_in_order_with_text_coalesced(self):
        from app.core.config import settings

        turn_id = await self.running_turn()
        chat = ScriptedChat([ev("session", turnId=turn_id), ev("text_delta", delta="Xin "), ev("text_delta", delta="chào"),
                             ev("tool_start", name="t"), ev("done", answer="Xin chào")])
        runner = self.runner(chat)
        original, settings.AGENT_EVENT_FLUSH_MS = settings.AGENT_EVENT_FLUSH_MS, 60_000
        try:
            runner.start(self.user, SimpleNamespace(turn_id=turn_id))
            events = await asyncio.wait_for(self.collect(runner, turn_id), 5)
        finally:
            settings.AGENT_EVENT_FLUSH_MS = original
        self.assertEqual([(e["id"], e["event"]) for e in events],
                         [(0, "session"), (1, "text_delta"), (2, "tool_start"), (3, "done")])
        self.assertEqual(events[1]["data"], {"delta": "Xin chào"})

    # TC-AI-01-02
    async def test_a_client_that_left_resumes_after_its_last_seq_while_the_turn_runs_on(self):
        turn_id = await self.running_turn()
        gate = asyncio.Event()
        runner = self.runner(ScriptedChat([ev("session"), ev("plan", steps=["a"]), "pause", ev("changed", changes=[]),
                                           ev("done", answer="x")], gate))
        runner.start(self.user, SimpleNamespace(turn_id=turn_id))
        seen = []
        async for event in runner.tail(turn_id):
            seen.append(event)
            if event["event"] == "plan":
                break  # the client leaves
        gate.set()
        rest = await asyncio.wait_for(self.collect(runner, turn_id, seen[-1]["id"]), 5)
        self.assertEqual([e["event"] for e in rest], ["changed", "done"])

    async def test_cancel_ends_the_turn_with_an_error_event(self):
        from app.sessions.entities import AgentTurn

        turn_id = await self.running_turn()
        runner = self.runner(ScriptedChat([ev("session"), "pause", ev("done", answer="never")], asyncio.Event()))
        runner.start(self.user, SimpleNamespace(turn_id=turn_id))
        await asyncio.sleep(0.05)
        self.assertTrue(runner.cancel(turn_id))
        events = await asyncio.wait_for(self.collect(runner, turn_id), 5)
        self.assertEqual(events[-1]["event"], "error")
        self.assertEqual(events[-1]["data"]["code"], "CANCELLED")
        async with self.sessions() as db:
            turn = await db.get(AgentTurn, turn_id)
        self.assertEqual((turn.status, turn.error_code), ("FAILED", "CANCELLED"))
        self.assertFalse(runner.cancel(turn_id))

    async def test_a_cancel_before_the_stream_starts_still_ends_the_turn(self):
        from app.sessions.entities import AgentTurn

        turn_id = await self.running_turn()
        runner = self.runner(ScriptedChat([ev("session"), ev("done", answer="never")]))
        runner.start(self.user, SimpleNamespace(turn_id=turn_id))
        await asyncio.sleep(0)
        self.assertTrue(runner.cancel(turn_id))
        events = await asyncio.wait_for(self.collect(runner, turn_id), 5)
        self.assertEqual(events[-1]["data"]["code"], "CANCELLED")
        async with self.sessions() as db:
            self.assertEqual((await db.get(AgentTurn, turn_id)).status, "FAILED")

    async def test_turns_left_running_by_a_stopped_process_end_interrupted_at_start(self):
        from app.sessions.entities import AgentTurn

        turn_id = await self.running_turn()
        runner = self.runner(ScriptedChat([]))
        self.assertEqual(await runner.sweep(), 1)
        events = await asyncio.wait_for(self.collect(runner, turn_id), 5)
        self.assertEqual([(e["id"], e["data"]["code"]) for e in events], [(0, "INTERRUPTED")])
        async with self.sessions() as db:
            self.assertEqual((await db.get(AgentTurn, turn_id)).error_code, "INTERRUPTED")

    async def test_a_retried_turn_starts_a_fresh_log(self):
        # a retry is a turn of its own: it logs from the start and the failed turn keeps its log
        failed, retry = await self.running_turn(), await self.running_turn()
        await asyncio.wait_for(self._run_to_end(failed, [ev("session"), ev("error", code="X")]), 5)
        events = await asyncio.wait_for(self._run_to_end(retry, [ev("session"), ev("done", answer="ok")]), 5)
        self.assertEqual([(e["id"], e["event"]) for e in events], [(0, "session"), (1, "done")])
        kept = await asyncio.wait_for(self.collect(self.runner(ScriptedChat([])), failed), 5)
        self.assertEqual([(e["id"], e["event"]) for e in kept], [(0, "session"), (1, "error")])

    async def _run_to_end(self, turn_id, script):
        runner = self.runner(ScriptedChat(script))
        runner.start(self.user, SimpleNamespace(turn_id=turn_id))
        await asyncio.gather(*runner._tasks.values())
        return await self.collect(runner, turn_id)


class TurnApiTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def test_a_turn_is_only_its_owners(self):
        from app.api.chat import _owned_turn
        from app.core.problem import ProblemDetailException
        from app.sessions.entities import AgentSession, AgentTurn

        now = datetime.now(timezone.utc)
        async with self.sessions() as db:
            db.add(AgentSession(id="s1", user_id="u1", persona="learner", placement="home", created_at=now, updated_at=now))
            await db.flush()
            db.add(AgentTurn(id="t1", session_id="s1", idempotency_key="k", status="RUNNING", user_message="hi", created_at=now))
            await db.commit()
            turn, session = await _owned_turn(db, "t1", support.user("u1"))
            self.assertEqual((turn.id, session.id), ("t1", "s1"))
            for turn_id, who in (("t1", "u2"), ("missing", "u1")):
                with self.assertRaises(ProblemDetailException) as raised:
                    await _owned_turn(db, turn_id, support.user(who))
                self.assertEqual(raised.exception.status, 404)

    async def test_a_finished_turn_reports_the_draft_it_built(self):
        from app.actions.service import ActionService
        from app.api.chat import _turn_result
        from app.sessions.entities import AgentTurn

        async with self.sessions() as db:
            action = await ActionService(db).propose(
                type_id="learning_path.create",
                payload={"title": "Frontend", "items": [{"courseId": "c", "lessonId": "l1", "phase": "A"},
                                                        {"courseId": "c", "lessonId": "l2", "phase": "B"}]},
                actor=support.user("u1"), persona="learner", capability_id="learner.learning_path",
                allowed_types=frozenset({"learning_path.create"}), session_id=None,
            )
            turn = AgentTurn(id="t", events=[{"event": "changed", "data": {"changes": [{"entity": "path_draft", "id": action.id}]}}])
            self.assertEqual(await _turn_result(db, turn),
                             {"kind": "path_draft", "actionId": action.id, "title": "Frontend", "phases": 2, "lessons": 2,
                              "complete": True})
            self.assertEqual(await _turn_result(db, AgentTurn(id="t2", events=[])), {"kind": "answer"})

    async def test_a_turn_that_failed_after_building_reports_its_draft_from_the_log(self):
        from datetime import datetime, timezone

        from app.actions.service import ActionService
        from app.api.chat import _turn_result
        from app.sessions.entities import AgentSession, AgentTurn, AgentTurnEvent

        now = datetime.now(timezone.utc)
        async with self.sessions() as db:
            action = await ActionService(db).propose(
                type_id="learning_path.create", payload={"title": "P", "items": [], "outline": ["A", "B", "C"]},
                actor=support.user("u1"), persona="learner", capability_id="learner.learning_path",
                allowed_types=frozenset({"learning_path.create"}), session_id=None,
            )
            db.add(AgentSession(id="s1", user_id="u1", persona="learner", placement="home", created_at=now, updated_at=now))
            await db.flush()
            turn = AgentTurn(id="t1", session_id="s1", idempotency_key="k", status="FAILED", user_message="m", created_at=now)
            db.add(turn)
            await db.flush()
            db.add(AgentTurnEvent(turn_id="t1", seq=0, event="changed", created_at=now,
                                  data={"changes": [{"entity": "path_draft", "id": action.id, "op": "created"}]}))
            await db.commit()
            result = await _turn_result(db, turn)
        self.assertEqual((result["kind"], result["complete"]), ("path_draft", False))
