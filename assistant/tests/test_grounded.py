"""Lane A through a whole chat turn: what the model is asked, what the learner sees, what is stored."""

import unittest

import httpx
from pydantic_ai import ModelMessagesTypeAdapter
from pydantic_ai.messages import ModelRequest, ModelResponse, TextPart, ToolReturnPart
from pydantic_ai.models.function import FunctionModel
from sqlalchemy import select

from app.agent.answers import evidence_check
from app.agent.persona import Placement
from evals import fixtures
from tests import support
from tests.test_chat import ChatTestBase

LESSON = {"courseId": "c-python", "lessonId": "c-python-l22"}


class GroundedTest(ChatTestBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        from app.knowledge.service import KnowledgeService

        self.pick, self.question = "learner.policy_qa", ""
        self.replies: list[str] = []
        # tools the streamed agent calls in one step
        self.together: list[tuple[str, dict]] = []
        async with self.sessions() as db:
            await KnowledgeService(db, support.FakeEmbedder()).replace_document(
                document_id="refund", source_type="POLICY", title="Chính sách hoàn tiền",
                content="Được hoàn tiền trong 7 ngày kể từ khi mua.", source_url=None, version=1, published_at=None)
            await db.commit()
        # which way the model was called: "written" is lane A's writer, "agent" the streamed agent
        self.calls: list[tuple[str, list]] = []

    def chat(self, embedder=None):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        def write(messages, info):
            routed = support.picks(info, self.pick, question=self.question)
            if routed:
                return routed
            self.calls.append(("written", messages))
            return ModelResponse(parts=[TextPart(self.replies.pop(0) if self.replies else "Được hoàn tiền trong 7 ngày.")])

        async def stream(messages, info):
            self.calls.append(("agent", messages))
            if self.together:
                calls, self.together = self.together, []
                for i, (name, args) in enumerate(calls):
                    yield {i: support.call(name, args, f"c{i}")[0]}
                return
            yield "Vòng for đi qua "
            yield "từng phần tử."

        model = FunctionModel(write, stream_function=stream)
        client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(support.course_access(fixtures.handler)))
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
        self.pick = "learner.progress_coach"
        service = self.chat()
        prepared, _ = await self.send(service, "tiến độ học tuần này", "k1")
        self.calls.clear()
        await self.send(service, "tiến độ học tuần này", "k2", session_id=prepared.session_id)
        self.assertEqual({kind for kind, _ in self.calls}, {"agent"})

    async def test_a_policy_follow_up_searches_the_policy_again(self):
        service = self.chat()
        prepared, _ = await self.send(service, "chính sách hoàn tiền", "k1")
        self.calls.clear()
        _, events = await self.send(service, "chính sách hoàn tiền", "k2", session_id=prepared.session_id)
        self.assertEqual([kind for kind, _ in self.calls], ["written"])
        self.assertIn("tool_result", [e["event"] for e in events])

    async def test_an_acknowledgement_after_a_policy_answer_is_not_searched_or_refused(self):
        service = self.chat()
        prepared, _ = await self.send(service, "chính sách hoàn tiền", "k1")
        self.pick = None
        for index, message in enumerate(("hiểu rồi", "tuyệt vời", "cảm ơn bạn")):
            self.calls.clear()
            _, events = await self.send(service, message, f"ack{index}", session_id=prepared.session_id)
            self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", "Vòng for đi qua từng phần tử."))
            self.assertNotIn("tool_start", [e["event"] for e in events])
            self.assertEqual([kind for kind, _ in self.calls], ["agent"])

    async def test_a_follow_up_question_after_a_policy_answer_is_searched_again(self):
        service = self.chat()
        prepared, _ = await self.send(service, "chính sách hoàn tiền", "k1")
        for index, message in enumerate(("còn nếu mình học 30% rồi thì sao", "mua tuần trước có được không")):
            self.calls.clear()
            self.question = f"hoàn tiền: {message}"
            _, events = await self.send(service, message, f"ask{index}", session_id=prepared.session_id)
            self.assertIn("knowledge_search_policy", [e["data"]["name"] for e in events if e["event"] == "tool_start"])
            self.assertIn(self.question, str(self.calls[0][1]))
            self.assertNotIn("agent", [kind for kind, _ in self.calls])

    async def test_a_question_about_the_lesson_on_screen_starts_with_its_transcript(self):
        self.pick = "learner.lesson_tutor"
        _, events = await self.send(self.chat(), "giải thích đoạn này", "k1", placement=Placement.LESSON_PLAYER,
                                    context=LESSON)
        self.assertEqual([kind for kind, _ in self.calls], ["agent"])
        seen = [part.tool_name for message in self.calls[0][1] for part in message.parts if part.part_kind == "tool-return"]
        self.assertEqual(seen, ["learning_get_lesson_transcript"])
        self.assertEqual(next(e["data"]["answer"] for e in events if e["event"] == "done"), "Vòng for đi qua từng phần tử.")
        parts = [part.part_kind for message in await self.stored() for part in message.parts]
        self.assertEqual(parts, ["user-prompt", "tool-call", "tool-return", "text"])

    async def test_progress_questions_start_with_the_overview_already_read(self):
        self.pick = "learner.progress_coach"
        _, events = await self.send(self.chat(), "tiến độ học tuần này", "k1")
        first = self.calls[0][1]
        seen = [part.tool_name for message in first for part in message.parts if part.part_kind == "tool-return"]
        self.assertEqual(seen, ["learning_get_my_learning_overview"])
        self.assertIn("done", [e["event"] for e in events])

    async def test_a_checked_answer_arrives_whole_once_it_passed(self):
        self.pick = "learner.lesson_tutor"
        _, events = await self.send(self.chat(), "giải thích đoạn này", "k1", placement=Placement.LESSON_PLAYER,
                                    context=LESSON)
        shown = [e for e in events if e["event"] in ("text_delta", "text_reset")]
        self.assertEqual([("text_delta", {"delta": "Vòng for đi qua từng phần tử."})],
                         [(e["event"], e["data"]) for e in shown])

    async def test_an_embedding_server_that_is_down_says_the_policy_cannot_be_read(self):
        from app.agent.language import POLICY_UNAVAILABLE

        _, events = await self.send(self.chat(support.FakeEmbedder(fail=True)), "chính sách hoàn tiền", "k1")
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", POLICY_UNAVAILABLE.text("vi")))

    async def test_two_searches_in_one_step_share_the_session_in_turn(self):
        self.pick = "learner.product_guide"
        self.together = [("search_guide_policy", {"question": f"hoàn tiền {i}"}) for i in range(4)]
        _, events = await self.send(self.chat(), "bật phụ đề ở đâu", "k1")
        self.assertEqual(events[-1]["event"], "done", events[-1])

    async def test_a_tool_call_written_as_text_is_never_shown(self):
        from app.agent.language import POLICY_UNAVAILABLE

        raw = '<｜DSML｜ calls><｜DSML｜ invoke name="share_link"></｜DSML｜ invoke>'
        self.replies = [raw]
        _, events = await self.send(self.chat(), "chính sách hoàn tiền", "k1")
        self.assertEqual(events[-1]["data"]["answer"], "Được hoàn tiền trong 7 ngày.")
        self.replies = [raw, raw]
        _, events = await self.send(self.chat(), "chính sách hoàn tiền", "k2")
        self.assertEqual(events[-1]["data"]["answer"], POLICY_UNAVAILABLE.text("vi"))

    async def test_a_follow_up_about_the_lesson_reads_it_again(self):
        self.pick = "learner.lesson_tutor"
        service = self.chat()
        prepared, _ = await self.send(service, "giải thích đoạn này", "k1", placement=Placement.LESSON_PLAYER, context=LESSON)
        self.calls.clear()
        _, events = await self.send(service, "còn while thì sao", "k2", session_id=prepared.session_id,
                                    placement=Placement.LESSON_PLAYER, context=LESSON)
        self.assertEqual([kind for kind, _ in self.calls], ["agent"])
        self.assertIn("learning_get_lesson_transcript", [e["data"]["name"] for e in events if e["event"] == "tool_start"])

    async def test_a_policy_question_beside_a_lab_is_answered_from_the_policy(self):
        lab = {"courseId": "c-python", "lessonId": "c-python-l22"}
        _, events = await self.send(self.chat(), "chính sách hoàn tiền", "k1", placement=Placement.LAB_PLAYER, context=lab)
        self.assertIn("knowledge_search_policy", [e["data"]["name"] for e in events if e["event"] == "tool_start"])
        self.assertIn("lab is theirs to do", self.calls[0][1][-1].instructions)

    async def test_a_talk_begun_beside_a_lesson_goes_on_in_the_path_workspace(self):
        service = self.chat()
        prepared, _ = await self.send(service, "chính sách hoàn tiền", "k1", placement=Placement.LESSON_PLAYER, context=LESSON)
        _, events = await self.send(service, "còn gì nữa", "k2", session_id=prepared.session_id,
                                    placement=Placement.LEARNING_PATH)
        self.assertEqual(events[-1]["event"], "done")


class StaffLaneTest(unittest.IsolatedAsyncioTestCase):
    async def start(self, placement, previous=None):
        from app.agent import grounded
        from app.agent.deps import AgentDeps, PageContext
        from app.agent.registry import registry

        every_permission = frozenset().union(*(c.permissions for c in registry.all()))
        available = registry.available(placement.persona, placement.value, every_permission, frozenset())
        deps = AgentDeps(user=support.user("u1"), persona=placement.persona, placement=placement, context=PageContext(),
                         session_id="s1", available={c.id: c for c in available}, client=None, propose=None,
                         previous_capability_id=previous)
        lane = await grounded._staff_lane("hi", deps, [], None, None, None)
        if lane:
            await lane.aclose()
        return deps

    async def test_a_page_with_one_job_starts_with_it_and_may_switch_to_help(self):
        deps = await self.start(Placement.INSTRUCTOR_QNA)
        self.assertIn("instructor.product_guide", deps.available)
        self.assertEqual((deps.selected.id, deps.preloaded, deps.routed), ("instructor.qna_assist", False, True))

    async def test_help_is_not_carried_into_the_next_question(self):
        deps = await self.start(Placement.INSTRUCTOR_COURSE, previous="instructor.product_guide")
        self.assertIsNone(deps.selected)
        deps = await self.start(Placement.INSTRUCTOR_COURSE, previous="instructor.course_author")
        self.assertEqual((deps.selected.id, deps.resumed), ("instructor.course_author", True))


class GuideRuleTest(unittest.TestCase):
    def test_only_a_learner_needs_the_policy_for_a_how_to_question_about_a_rule(self):
        turn = [ModelRequest([ToolReturnPart("search_product_guides", {"passages": [{"id": "g"}]}, "c1")])]
        question = "sửa điều kiện cấp chứng chỉ ở đâu"
        self.assertIsNone(evidence_check("instructor.product_guide", turn, question))
        self.assertIsNone(evidence_check("admin.product_guide", turn, question))
        self.assertIsNotNone(evidence_check("learner.product_guide", turn, question))


if __name__ == "__main__":
    unittest.main()
