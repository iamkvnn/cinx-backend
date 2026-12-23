"""Deep links: every id checked against the learning service, titles read from it, never from the model."""

import unittest
from types import SimpleNamespace

import httpx

from tests import support
from tests.test_chat import ChatTestBase


PATHS = [{"id": "p1", "title": "Frontend", "items": [
    {"lessonId": "a", "phase": "Nền tảng", "isCompleted": True, "orderIndex": 1},
    {"lessonId": "b", "phase": "Dữ liệu", "isCompleted": False, "orderIndex": 2},
]}]
CURRICULUM = {"courseId": "c1", "sections": [{"title": "Chương 1", "lessons": [
    {"id": "l1", "title": "Route và loader", "videoDurationSeconds": 600},
]}]}


def transport() -> httpx.MockTransport:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/v1/learning/paths":
            return httpx.Response(200, json={"success": True, "message": "", "data": PATHS})
        if request.url.path == "/api/v1/courses/c1/curriculum":
            return httpx.Response(200, json={"success": True, "message": "", "data": CURRICULUM})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "unknown"})

    return httpx.MockTransport(handler)


class LinksTest(unittest.IsolatedAsyncioTestCase):
    def deps(self, draft=None):
        from app.tools.http import ServiceClient

        async def find_draft(types):
            return draft

        return SimpleNamespace(user=support.user("u1", token="t"), session_id="s1", find_draft=find_draft,
                               client=ServiceClient(support.FakeExchanger(), transport=transport()))

    async def test_a_path_link_names_the_phase_the_learner_is_in(self):
        from app.agent.links import resolve

        link = await resolve(self.deps(), "path", "p1", None, None, None)
        self.assertEqual(link, {"kind": "path", "pathId": "p1", "title": "Frontend", "subtitle": "Dữ liệu"})

    async def test_a_lesson_link_carries_a_moment_inside_the_video(self):
        from app.agent.links import LinkError, resolve

        link = await resolve(self.deps(), "lesson", None, "c1", "l1", 192)
        self.assertEqual((link["title"], link["subtitle"], link["seconds"]), ("Route và loader", "Chương 1", 192))
        with self.assertRaises(LinkError):
            await resolve(self.deps(), "lesson", None, "c1", "l1", 601)
        with self.assertRaises(LinkError):
            await resolve(self.deps(), "lesson", None, "c1", "invented", None)

    async def test_ids_the_learner_does_not_have_are_refused(self):
        from app.agent.links import LinkError, resolve

        for args in (("path", "p2", None, None, None), ("workspace", None, None, None, None), ("page", None, None, None, None)):
            with self.assertRaises(LinkError):
                await resolve(self.deps(), *args)

    async def test_a_workspace_link_opens_this_conversations_draft(self):
        from app.agent.links import resolve

        link = await resolve(self.deps(draft={"payload": {"title": "Nháp"}}), "workspace", None, None, None, None)
        self.assertEqual(link, {"kind": "workspace", "sessionId": "s1", "title": "Nháp"})


class LimitsTest(unittest.TestCase):
    def test_a_turn_takes_the_largest_caps_of_its_capabilities(self):
        from app.agent.registry import registry
        from app.agent.runtime import turn_deadline, usage_limits
        from app.core.config import settings

        search, path = registry.get("learner.course_search"), registry.get("learner.learning_path")
        self.assertEqual(usage_limits([search]).request_limit, settings.AGENT_MAX_MODEL_REQUESTS)
        self.assertEqual((usage_limits([search, path]).request_limit, usage_limits([search, path]).tool_calls_limit), (30, 50))
        self.assertEqual(turn_deadline([search]), settings.AGENT_TURN_DEADLINE_SECONDS)
        self.assertEqual(turn_deadline([search, path]), 420.0)


class LinkEventTest(ChatTestBase):
    async def test_a_link_the_agent_shares_reaches_the_stream(self):
        service = self.service([
            ("share_link", {"kind": "lesson", "course_id": "c1", "lesson_id": "c1-l2", "seconds": 30}),
            "Mở bài ở thẻ bên dưới.",
        ])
        _, events = await self.turn(service)
        links = [e["data"] for e in events if e["event"] == "link"]
        self.assertEqual(links, [{"kind": "lesson", "courseId": "c1", "lessonId": "c1-l2", "title": "L2", "subtitle": "S",
                                  "seconds": 30}])

    async def test_the_model_writes_the_answer_after_the_card(self):
        answer = "Hàm range tạo các số từ 0 đến 4, ở đoạn 00:30 của bài L2."
        service = self.service([
            ["Để mình mở bài đó.", ("share_link", {"kind": "lesson", "course_id": "c1", "lesson_id": "c1-l2", "seconds": 30})],
            answer,
        ])
        _, events = await self.turn(service)
        names = [e["event"] for e in events]
        self.assertEqual(len(self.seen), 2)
        self.assertIn("link", names)
        self.assertIn("text_reset", names)
        self.assertEqual(next(e["data"]["answer"] for e in events if e["event"] == "done"), answer)

    async def test_an_answer_written_before_the_card_is_kept(self):
        answer = "Lộ trình có 6 bài, bạn đã xong 3 nên còn 3 bài, tiếp theo là bài L2."
        service = self.service([
            [answer, ("share_link", {"kind": "lesson", "course_id": "c1", "lesson_id": "c1-l2"})],
            "Thẻ ở bên dưới.",
        ])
        _, events = await self.turn(service)
        self.assertNotIn("text_reset", [e["event"] for e in events])
        self.assertEqual(next(e["data"]["answer"] for e in events if e["event"] == "done"), answer + "\n\nThẻ ở bên dưới.")

    async def test_the_kept_answer_is_joined_for_a_capability_that_holds_its_text(self):
        from app.agent.answers import said_before_a_link
        from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart

        turn = [ModelResponse(parts=[TextPart(content="Ở 02:10 và 01:15."), ToolCallPart(tool_name="share_link", args={})]),
                ModelResponse(parts=[TextPart(content="Để mình đọc."), ToolCallPart(tool_name="search", args={})])]
        self.assertEqual(said_before_a_link(turn), "Ở 02:10 và 01:15.")

    async def test_the_same_link_twice_is_one_card_and_a_turn_shares_at_most_three(self):
        lesson = {"kind": "lesson", "course_id": "c1", "lesson_id": "c1-l1"}
        service = self.service([
            ("share_link", lesson),
            ("share_link", lesson),
            ("share_link", {**lesson, "lesson_id": "c1-l2"}),
            ("share_link", {**lesson, "lesson_id": "c1-l3"}),
            ("share_link", {**lesson, "course_id": "c2", "lesson_id": "c2-l1"}),
            "Đây là các bài.",
        ])
        _, events = await self.turn(service)
        self.assertEqual([e["data"]["lessonId"] for e in events if e["event"] == "link"], ["c1-l1", "c1-l2", "c1-l3"])
