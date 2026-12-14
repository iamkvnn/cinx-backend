"""Lane A through a whole chat turn: what the model is asked, what the learner sees, what is stored."""

import unittest

import httpx
from pydantic_ai import ModelMessagesTypeAdapter
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel
from sqlalchemy import select

from app.agent import router
from app.agent.persona import Placement
from evals import fixtures
from tests import support
from tests.test_chat import ChatTestBase

LESSON = {"courseId": "c-python", "lessonId": "c-python-l22"}


class GroundedTest(ChatTestBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        router._vectors.clear()
        # which way the model was called: "written" is lane A's writer, "agent" the streamed agent
        self.calls: list[tuple[str, list]] = []

    def chat(self, embedder=None):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        def write(messages, info):
            self.calls.append(("written", messages))
            return ModelResponse(parts=[TextPart("Được hoàn tiền trong 7 ngày.")])

        async def stream(messages, info):
            self.calls.append(("agent", messages))
            yield "Vòng for đi qua "
            yield "từng phần tử."

        model = FunctionModel(write, stream_function=stream)
        client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(fixtures.handler))
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: model,
                           embedder=embedder or support.FakeEmbedder())

    async def send(self, service, message, key, session_id=None, placement=Placement.HOME, context=None):
        from app.agent.deps import PageContext
        from app.sessions.chat import ChatRequest

        request = ChatRequest(message=message, sessionId=session_id, placement=placement,
                              context=PageContext(**(context or {})))
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.learner, request, key)
        return prepared, [event async for event in service.stream(self.learner, prepared)]

    async def stored(self):
        from app.sessions.entities import AgentTurn

        async with self.sessions() as db:
            turn = (await db.scalars(select(AgentTurn).order_by(AgentTurn.created_at))).first()
        return ModelMessagesTypeAdapter.validate_python(turn.model_messages)

    async def test_a_policy_question_is_searched_by_code_and_answered_in_one_call(self):
        _, events = await self.send(self.chat(), "chính sách hoàn tiền", "k1")
        names = [e["event"] for e in events]
        self.assertEqual([kind for kind, _ in self.calls], ["written"])
        for name in ("capability_selected", "tool_start", "tool_result", "text_delta", "done"):
            self.assertIn(name, names)
        parts = [part.part_kind for message in await self.stored() for part in message.parts]
        self.assertEqual(parts, ["user-prompt", "tool-call", "tool-return", "text"])

    async def test_the_next_question_in_the_same_capability_goes_to_the_agent(self):
        service = self.chat()
        prepared, _ = await self.send(service, "chính sách hoàn tiền", "k1")
        self.calls.clear()
        await self.send(service, "chính sách hoàn tiền", "k2", session_id=prepared.session_id)
        self.assertEqual({kind for kind, _ in self.calls}, {"agent"})

    async def test_a_question_about_the_lesson_on_screen_starts_with_its_transcript(self):
        _, events = await self.send(self.chat(), "giải thích đoạn này", "k1", placement=Placement.LESSON_PLAYER,
                                    context=LESSON)
        self.assertEqual([kind for kind, _ in self.calls], ["agent"])
        seen = [part.tool_name for message in self.calls[0][1] for part in message.parts if part.part_kind == "tool-return"]
        self.assertEqual(seen, ["learning_get_lesson_transcript"])
        self.assertEqual(next(e["data"]["answer"] for e in events if e["event"] == "done"), "Vòng for đi qua từng phần tử.")
        parts = [part.part_kind for message in await self.stored() for part in message.parts]
        self.assertEqual(parts, ["user-prompt", "tool-call", "tool-return", "text"])

    async def test_progress_questions_start_with_the_overview_already_read(self):
        from app.capabilities.learner.coach import progress_coach

        _, events = await self.send(self.chat(), progress_coach.examples[0], "k1")
        first = self.calls[0][1]
        seen = [part.tool_name for message in first for part in message.parts if part.part_kind == "tool-return"]
        self.assertEqual(seen, ["learning_get_my_learning_overview"])
        self.assertIn("done", [e["event"] for e in events])

    async def test_a_checked_answer_arrives_whole_once_it_passed(self):
        _, events = await self.send(self.chat(), "giải thích đoạn này", "k1", placement=Placement.LESSON_PLAYER,
                                    context=LESSON)
        shown = [e for e in events if e["event"] in ("text_delta", "text_reset")]
        self.assertEqual([("text_delta", {"delta": "Vòng for đi qua từng phần tử."})],
                         [(e["event"], e["data"]) for e in shown])

    async def test_an_embedding_server_that_is_down_still_answers(self):
        _, events = await self.send(self.chat(support.FakeEmbedder(fail=True)), "chính sách hoàn tiền", "k1")
        self.assertEqual({kind for kind, _ in self.calls}, {"agent"})
        self.assertIn("done", [e["event"] for e in events])


if __name__ == "__main__":
    unittest.main()
