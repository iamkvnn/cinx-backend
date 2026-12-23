"""Lane B through a whole chat turn: a new path from two model calls, and what happens when a write fails."""

import json
import unittest
from unittest.mock import patch

import httpx
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel
from sqlalchemy import select

from app.agent import planned
from app.llm import structured
from evals import fixtures
from tests import support
from tests.test_chat import ChatTestBase

ASK = "build me a learning path"


class PlannedTest(ChatTestBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        structured._prompted.clear()
        self.calls: list[str] = []
        self.intent, self.new_path = "create", True

    def chat(self):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        def write(messages, info):
            routed = support.picks(info, "learner.learning_path", new_path=self.new_path)
            if routed:
                return routed
            asked = messages[-1].parts[-1].content
            if "<catalog>" in asked:
                self.calls.append("plan")
                plan = {"covered": True, "title": "SQL", "description": "d", "message": "Bản nháp đã sẵn sàng.",
                        "phases": [{"name": name, "lessons": [n]} for n, name in enumerate(("Một", "Hai", "Ba"), 1)]}
                return ModelResponse(parts=[TextPart(json.dumps(plan, ensure_ascii=False))])
            self.calls.append("brief")
            return ModelResponse(parts=[TextPart(json.dumps({"intent": self.intent, "goal": "sql", "queries": ["sql"]}))])

        async def stream(messages, info):
            self.calls.append("agent")
            yield "Đây là lộ trình của bạn?"

        model = FunctionModel(write, stream_function=stream)
        client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(fixtures.handler))
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: model,
                           embedder=support.FakeEmbedder())

    async def send(self):
        from app.sessions.chat import ChatRequest

        service = self.chat()
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.learner, ChatRequest(message=ASK), "k1")
        return [event async for event in service.stream(self.learner, prepared)]

    async def draft(self):
        from app.actions.entities import PendingAction

        async with self.sessions() as db:
            return (await db.scalars(select(PendingAction))).one()

    async def test_a_new_path_is_planned_in_two_calls_and_written_by_code(self):
        events = await self.send()
        self.assertEqual(self.calls, ["brief", "plan"])
        self.assertEqual(next(e["data"]["answer"] for e in events if e["event"] == "done"), "Bản nháp đã sẵn sàng.")
        self.assertIn("link", [e["event"] for e in events])
        payload = (await self.draft()).payload
        self.assertEqual([item["phase"] for item in payload["items"]], ["Một", "Hai", "Ba"])
        self.assertIsNone(payload.get("outline"))

    async def test_a_failed_write_names_what_is_missing_and_does_not_start_over(self):
        real = planned.learning_path_add_phase

        async def second_fails(ctx, phase, items):
            if phase == "Hai":
                raise RuntimeError("store down")
            return await real(ctx, phase, items)

        with patch.object(planned, "learning_path_add_phase", second_fails):
            events = await self.send()
        answer = next(e["data"]["answer"] for e in events if e["event"] == "done")
        self.assertIn("Hai, Ba", answer)
        self.assertNotIn("agent", self.calls)
        self.assertEqual((await self.draft()).payload["outline"], ["Một", "Hai", "Ba"])

    async def test_an_empty_keyword_search_is_not_taken_as_no_course(self):
        async def keyword_only(ctx, query, **kwargs):
            return {"query": query, "topicMatched": False, "fallback": "keyword", "results": []}

        with patch.object(planned, "learning_search_courses", keyword_only):
            await self.send()
        self.assertEqual(self.calls[:2], ["brief", "agent"])

    async def test_a_request_that_is_not_for_a_new_path_goes_to_the_agent(self):
        self.intent = "other"
        events = await self.send()
        self.assertEqual(self.calls[:2], ["brief", "agent"])
        self.assertIn("done", [e["event"] for e in events])

    async def test_a_question_about_a_path_is_not_planned(self):
        self.new_path = False
        await self.send()
        self.assertEqual(set(self.calls), {"agent"})

    def test_a_plan_over_the_learners_limits_is_sent_back(self):
        from app.agent.planned import Phase, Plan, problems

        lessons = {n: {"courseId": "a" if n < 3 else "b", "lessonId": f"l{n}"} for n in range(1, 5)}
        phases = [Phase(name="one", lessons=[1, 2]), Phase(name="two", lessons=[3]), Phase(name="three", lessons=[4])]
        fields = {"covered": True, "title": "t", "description": "d", "phases": phases, "message": "m"}
        prices = {"a": 300000, "b": 299000}
        self.assertEqual([], problems(Plan(**fields, max_lessons=4, max_price=600000), lessons, prices))
        wrong = " ".join(problems(Plan(**fields, max_lessons=3, max_price=500000, left_out=[2]), lessons, prices))
        for said in ("at most 3 lessons", "599000 VND", "leave out lessons [2]"):
            self.assertIn(said, wrong)


if __name__ == "__main__":
    unittest.main()
