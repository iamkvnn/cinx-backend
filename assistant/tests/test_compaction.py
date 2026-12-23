import unittest

import httpx

from tests import support


def windows(status: int = 404, models: list | None = None, record: list | None = None):
    """A context-window resolver whose model server answers with `models`, or fails with `status`."""
    from app.llm.context_window import ContextWindows

    def handle(request: httpx.Request) -> httpx.Response:
        if record is not None:
            record.append(request.url.path)
        if models is None:
            return httpx.Response(status)
        return httpx.Response(200, json={"object": "list", "data": models})

    return ContextWindows(transport=httpx.MockTransport(handle))


def dual_model(answers: list[str], summary: str = "- Học 5 ngày mỗi tuần, đang trễ 2 ngày"):
    """Streams the chat answers in order; a plain run (the summariser) gets `summary`."""
    from pydantic_ai.messages import ModelResponse, TextPart
    from pydantic_ai.models.function import FunctionModel

    remaining = list(answers)
    seen: list = []

    async def stream(messages, info):
        seen.append(messages)
        yield remaining.pop(0)

    def summarise(messages, info):
        seen.append(messages)
        return ModelResponse(parts=[TextPart(summary)])

    return FunctionModel(function=summarise, stream_function=stream, model_name="fake-model"), seen


class ContextWindowsTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_env_map_wins_over_the_server(self):
        from unittest.mock import patch

        from app.core.config import settings

        record: list = []
        resolver = windows(models=[{"id": "m", "max_model_len": 8192}], record=record)
        with patch.object(settings, "LLM_MODEL_CONTEXT", {"m": 4096}):
            self.assertEqual(await resolver.limit("m"), 4096)
        self.assertEqual(record, [])

    async def test_the_server_says_how_long_each_model_runs(self):
        resolver = windows(models=[{"id": "qwen", "max_model_len": 32768}, {"id": "gemma", "max_model_len": 131072}])
        self.assertEqual(await resolver.limit("qwen"), 32768)
        self.assertEqual(await resolver.limit("gemma"), 131072)

    async def test_a_silent_server_falls_back_and_is_not_asked_again_at_once(self):
        from app.core.config import settings

        record: list = []
        resolver = windows(status=404, record=record)
        self.assertEqual(await resolver.limit("unknown"), settings.LLM_CONTEXT_WINDOW_FALLBACK)
        self.assertEqual(await resolver.limit("unknown"), settings.LLM_CONTEXT_WINDOW_FALLBACK)
        self.assertEqual(len(record), 1)


# large enough for the output budget and the tool schemas a real request carries
WINDOW = 32_768


class CompactionTestBase(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService

        self.sessions = await support.memory_store(self)
        self.learner = support.user("u1")
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
        await support.grant_credits(self.sessions, "u1")

    def service(self, answers: list[str]):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        self.model, self.seen = dual_model(answers)
        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: self.model,
                           windows=windows(models=[{"id": "fake-model", "max_model_len": WINDOW}]))

    async def turn(self, service, message="hi", key="k1", session_id=None, attachments=None):
        from app.sessions.chat import ChatRequest

        request = ChatRequest(message=message, sessionId=session_id, attachments=attachments or [])
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.learner, request, key)
        return prepared, [event async for event in service.stream(self.learner, prepared)]

    async def conversation(self, service, turns: int) -> str:
        prepared, _ = await self.turn(service, "câu 1", "k1")
        for n in range(2, turns + 1):
            await self.turn(service, f"câu {n}", f"k{n}", prepared.session_id)
        return prepared.session_id


class ContextUsageTest(CompactionTestBase):
    async def test_done_reports_how_full_the_window_is_and_the_turn_keeps_it(self):
        from app.sessions.entities import AgentTurn

        prepared, events = await self.turn(self.service(["xin chào"]))
        context = events[-1]["data"]["context"]
        self.assertEqual(context["limit"], WINDOW)
        self.assertGreater(context["tokens"], 0)
        async with self.sessions() as db:
            turn = await db.get(AgentTurn, prepared.turn_id)
        self.assertEqual((turn.context_tokens, turn.context_limit), (context["tokens"], WINDOW))

    async def test_two_attachments_reach_the_prompt_and_a_third_is_refused(self):
        from pydantic import ValidationError

        from app.agent.deps import ContextRef
        from app.sessions.chat import ChatRequest

        refs = [ContextRef(kind="course", id="c-react", label="React 19"), ContextRef(kind="study_plan", id="week", label="Kế hoạch tuần")]
        await self.turn(self.service(["ok"]), attachments=refs)
        instructions = self.seen[-1][-1].instructions
        self.assertIn("The user attached: course 'React 19' (id c-react); study_plan", instructions)
        with self.assertRaises(ValidationError):
            ChatRequest(message="hi", attachments=[*refs, ContextRef(kind="lesson", id="l1")])


class CompactTest(CompactionTestBase):
    async def test_compacting_folds_all_but_the_kept_turns_and_charges_credits(self):
        from sqlalchemy import select

        from app.billing.entities import CreditCounter
        from app.sessions.entities import AgentSession

        service = self.service([f"đáp {n}" for n in range(1, 7)])
        session_id = await self.conversation(service, 6)
        async with self.sessions() as db:
            used_before = (await db.scalars(select(CreditCounter))).one().used
            result = await service.compactor.compact(db, await db.get(AgentSession, session_id), "u1")
        self.assertEqual(result.compacted_messages, 4)
        self.assertEqual(result.context_limit, WINDOW)
        async with self.sessions() as db:
            session = await db.get(AgentSession, session_id)
            history = await service._history(db, session_id)
            used_after = (await db.scalars(select(CreditCounter))).one().used
        self.assertIn("trễ 2 ngày", session.summary)
        self.assertEqual(len([m for m in history if m.kind == "request"]), 4)
        self.assertGreater(used_after, used_before)

    async def test_the_next_turn_reads_the_summary_instead_of_the_folded_turns(self):
        from app.sessions.entities import AgentSession

        service = self.service([f"đáp {n}" for n in range(1, 8)])
        session_id = await self.conversation(service, 6)
        async with self.sessions() as db:
            await service.compactor.compact(db, await db.get(AgentSession, session_id), "u1")
        await self.turn(service, "câu 7", "k7", session_id)
        prompt = str(self.seen[-1])
        self.assertIn("Earlier in this conversation (a summary", prompt)
        self.assertNotIn("câu 1", prompt)
        self.assertIn("câu 6", prompt)

    async def test_the_estimate_after_compacting_starts_from_the_last_real_context(self):
        from sqlalchemy import select

        from app.sessions.entities import AgentSession, AgentTurn

        service = self.service([f"đáp {n}" for n in range(1, 7)])
        session_id = await self.conversation(service, 6)
        async with self.sessions() as db:
            last = (await db.scalars(select(AgentTurn).order_by(AgentTurn.created_at.desc()).limit(1))).one()
            last.context_tokens = 30_000
            await db.commit()
            result = await service.compactor.compact(db, await db.get(AgentSession, session_id), "u1")
        # folding two short turns removes a few tokens; the summary adds some back
        self.assertLess(abs(result.context_tokens - 30_000), 100)

    async def test_a_short_conversation_has_nothing_to_compact(self):
        from app.sessions.entities import AgentSession

        service = self.service(["a", "b"])
        session_id = await self.conversation(service, 2)
        async with self.sessions() as db:
            self.assertIsNone(await service.compactor.compact(db, await db.get(AgentSession, session_id), "u1"))

    async def test_a_turn_after_a_full_window_compacts_first(self):
        from sqlalchemy import select

        from app.sessions.entities import AgentSession, AgentTurn

        service = self.service([f"đáp {n}" for n in range(1, 8)])
        session_id = await self.conversation(service, 6)
        async with self.sessions() as db:
            last = (await db.scalars(select(AgentTurn).order_by(AgentTurn.created_at.desc()).limit(1))).one()
            last.context_tokens, last.context_limit = 30_000, WINDOW
            await db.commit()
        _, events = await self.turn(service, "câu 7", "k7", session_id)
        names = [event["event"] for event in events]
        self.assertEqual(names[:2], ["session", "compacted"])
        self.assertEqual(events[1]["data"]["compactedMessages"], 4)
        async with self.sessions() as db:
            self.assertEqual(events[1]["data"]["summaryTurnId"], (await db.get(AgentSession, session_id)).summary_turn_id)
        self.assertEqual(names[-1], "done")


if __name__ == "__main__":
    unittest.main()
