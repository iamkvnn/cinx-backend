import inspect
import unittest
from datetime import timedelta
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock, patch

from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior

from app.actions import workflow as actions
from app.api import chat
from app.core.problem import ProblemDetailException

from app.lesson_drafts import workflow as drafts
from app.lesson_drafts.entities import LessonDraft
from app.sessions.chat import utcnow
from app.sessions.entities import AgentSession, AgentTurn
from tests.support import memory_store, user

run_step = inspect.unwrap(actions.execute_step)


class ActionWorkflowTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_recovered_workflow_asks_for_approval_again(self):
        self.assertEqual(await run_step("a1", None), "REAPPROVAL_REQUIRED")
        self.assertEqual(await run_step("a1", "gone"), "REAPPROVAL_REQUIRED")

    async def test_the_approval_in_memory_is_used(self):
        execute = AsyncMock(return_value="EXECUTED")
        with patch.object(actions._executor, "execute", execute), patch.dict(actions._tokens, {"ap": ("token", 2)}):
            self.assertEqual(await run_step("a1", "ap"), "EXECUTED")
        execute.assert_awaited_once_with("a1", "token", 2)
        with patch.object(actions._executor, "fail", AsyncMock(return_value="FAILED")):
            self.assertEqual(await inspect.unwrap(actions.fail_step)("a1"), "FAILED")

    async def test_a_failed_step_is_reconciled_only_while_the_approval_lives(self):
        flow = inspect.unwrap(actions.execute_action_workflow)
        with patch.object(actions, "execute_step", AsyncMock(side_effect=RuntimeError("x"))), \
                patch.object(actions, "fail_step", AsyncMock(return_value="FAILED")):
            self.assertEqual(await flow("a1", "gone"), "REAPPROVAL_REQUIRED")
            with patch.dict(actions._tokens, {"ap": ("t", None)}):
                self.assertEqual(await flow("a1", "ap"), "FAILED")
        with patch.object(actions, "execute_step", AsyncMock(return_value="EXECUTED")):
            self.assertEqual(await flow("a1", "ap"), "EXECUTED")

    async def test_each_approval_starts_its_own_workflow_and_forgets_the_token(self):
        handle = SimpleNamespace(get_result=AsyncMock())
        with patch.object(actions, "DBOS", SimpleNamespace(start_workflow_async=AsyncMock(return_value=handle))), \
                patch.object(actions, "SetWorkflowID", MagicMock()):
            await actions.run_action("a1", "token", 1)
        handle.get_result.assert_awaited_once()
        self.assertEqual(actions._tokens, {})


class DraftWorkflowTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_steps_pass_the_run_on(self):
        produce, finish = AsyncMock(return_value="open"), AsyncMock()
        with patch.object(drafts, "produce_first_draft", produce), patch.object(drafts, "finish", finish):
            self.assertEqual(await inspect.unwrap(drafts.lesson_draft_step)("d1"), "open")
            await inspect.unwrap(drafts.lesson_finish_step)("d1", "Boom", "r1")
        self.assertEqual(produce.await_args.kwargs["run_id"], "legacy")
        self.assertEqual(finish.await_args.args[1:], ("d1", "Boom", "r1"))

    async def test_a_dead_job_closes_the_draft(self):
        flow = inspect.unwrap(drafts.lesson_draft_workflow)
        close = AsyncMock()
        with patch.object(drafts, "lesson_draft_step", AsyncMock(side_effect=RuntimeError("x"))), \
                patch.object(drafts, "lesson_finish_step", close):
            self.assertEqual(await flow("d1", "r1"), "failed")
        close.assert_awaited_once_with("d1", "RuntimeError", "r1")
        with patch.object(drafts, "lesson_draft_step", AsyncMock(return_value="open")):
            self.assertEqual(await flow("d1", "r1"), "open")
        with patch.object(drafts, "DBOS", SimpleNamespace(start_workflow_async=AsyncMock())) as dbos, \
                patch.object(drafts, "SetWorkflowID", MagicMock()):
            await drafts.start_lesson_draft("d1", "r1")
        dbos.start_workflow_async.assert_awaited_once()

    async def test_recovery_closes_stalled_drafts_and_sends_waiting_ones(self):
        sessions = await memory_store(self)
        async with sessions() as db:
            for key, age, waiting in (("old", 2, False), ("new", 0, True)):
                stamp = utcnow() - timedelta(hours=age)
                db.add(LessonDraft(id=key, course_id="c", lesson_id=key, lesson_type="VIDEO", created_by="u",
                                   owner_id="u", brief="b", language="vi", target_minutes=3, status="DRAFTING",
                                   run_id=f"run-{key}", dispatch_pending=waiting, scenes=[], version=1,
                                   created_at=stamp, updated_at=stamp))
            await db.commit()
        dispatch = AsyncMock()
        with patch.object(drafts, "SessionLocal", sessions), patch.object(drafts, "dispatch", dispatch):
            await drafts.recover_dispatches()
        self.assertEqual(dispatch.await_args.args[1:], ("new", "run-new"))
        async with sessions() as db:
            self.assertEqual((await db.get(LessonDraft, "old")).status, "FAILED")


class ChatApiGuardsTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await memory_store(self)
        async with self.sessions() as db:
            db.add(AgentSession(id="s1", user_id="u1", persona="learner", placement="global_drawer",
                                created_at=utcnow(), updated_at=utcnow(), compacted_messages=0))
            await db.commit()

    async def add_turn(self, status="COMPLETED", turn_id="t1", events=None):
        async with self.sessions() as db:
            db.add(AgentTurn(id=turn_id, session_id="s1", idempotency_key=turn_id, status=status, user_message="hi",
                             events=events, input_tokens=0, output_tokens=0, credits_charged=0, created_at=utcnow()))
            await db.commit()

    async def test_a_turn_needs_both_request_keys(self):
        for key, client_id in ((None, "c"), ("  ", "c"), ("k" * 121, "c"), ("k", None)):
            with self.assertRaises(ProblemDetailException) as refused:
                await chat.chat(SimpleNamespace(clientRequestId=client_id), db=None, user=user(), idempotency_key=key)
            self.assertEqual(refused.exception.status, 400)

    async def test_an_account_without_a_persona_is_refused(self):
        with self.assertRaises(ProblemDetailException):
            chat._any_persona(user(permissions=frozenset()))

    def test_history_never_repeats_tool_arguments(self):
        self.assertEqual(chat._history_event("tool_start", {"input": {"secret": 1}})["data"]["input"], {})
        card = {"id": "a"}
        copied = chat._history_event("action_required", {"pendingAction": card})["data"]["pendingAction"]
        self.assertIsNot(copied, card)

    async def test_a_card_whose_action_is_gone_reads_as_expired(self):
        events = [{"event": "action_required", "data": {"pendingAction": {"id": "none", "status": "PENDING"}}}]
        async with self.sessions() as db:
            session = await db.get(AgentSession, "s1")
            self.assertEqual(await chat._refresh_actions(db, session, events), [])
            self.assertEqual(await chat._refresh_actions(db, session, []), [])
        self.assertEqual(events[0]["data"]["pendingAction"]["status"], "EXPIRED")

    async def test_compacting_says_why_it_could_not(self):
        cases = ((ModelAPIError("m", "down"), 503), (UnexpectedModelBehavior("bad"), 502), (None, 409))
        for failure, status in cases:
            compact = AsyncMock(side_effect=failure) if failure else AsyncMock(return_value=None)
            with patch.object(chat.chat_service, "compact_session", compact), \
                    patch.object(chat, "_owned", AsyncMock(return_value=SimpleNamespace(id="s1"))):
                with self.assertRaises(ProblemDetailException) as refused:
                    await chat.compact_session("s1", db=None, user=user())
            self.assertEqual(refused.exception.status, status)

    async def test_cancelling_a_turn_nobody_runs_closes_it(self):
        await self.add_turn("RUNNING")
        end = AsyncMock()
        with patch.object(chat.turn_runner, "cancel", lambda turn_id: False), \
                patch.object(chat.turn_runner, "end", end), \
                patch.object(chat, "_owned_turn", AsyncMock(return_value=(SimpleNamespace(id="t1", status="RUNNING"), None))):
            async with self.sessions() as db:
                response = await chat.cancel_turn("t1", db=db, user=user())
        self.assertEqual(response.status_code, 202)
        end.assert_awaited_once()

    async def test_failed_turns_replay_from_the_log_and_the_chat_can_be_deleted(self):
        await self.add_turn("FAILED", "t1")
        await self.add_turn("COMPLETED", "t2", events=[{"event": "plan", "data": {"steps": []}}, {"event": "text_delta", "data": {}}])
        async def owned(db, session_id, who):
            return await db.get(AgentSession, session_id)

        with patch.object(chat, "_owned", owned), \
                patch.object(chat, "_session_detail", AsyncMock(return_value={"id": "s1"})):
            async with self.sessions() as db:
                body = await chat.session_messages("s1", db=db, user=user())
            self.assertEqual([len(turn["events"]) for turn in body["turns"]], [0, 1])
            with patch.object(chat.chat_service, "ensure_idle", AsyncMock()):
                async with self.sessions() as db:
                    self.assertEqual((await chat.delete_session("s1", db=db, user=user())).status_code, 204)
        async with self.sessions() as db:
            self.assertIsNone(await db.get(AgentSession, "s1"))
