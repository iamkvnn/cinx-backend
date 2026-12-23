import unittest
from datetime import timedelta
from unittest.mock import AsyncMock, patch

import httpx

from tests import support


class ChatTestBase(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService

        self.sessions = await support.memory_store(self)
        self.learner = support.user("u1")
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
        await support.grant_credits(self.sessions, "u1")

    def service(self, steps):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        self.model, self.seen = support.scripted_model(steps)
        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: self.model)

    async def turn(self, service, message="hi", key="k1", session_id=None, caller=None):
        from app.sessions.chat import ChatRequest

        caller = caller or self.learner
        async with self.sessions() as db:
            prepared = await service.prepare(db, caller, ChatRequest(message=message, sessionId=session_id), key)
        return prepared, [event async for event in service.stream(caller, prepared)]


class ChatPreconditionsTest(ChatTestBase):
    async def test_policy_must_be_accepted_first(self):
        from app.core.problem import ProblemDetailException
        from app.sessions.chat import ChatRequest

        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await self.service([]).prepare(db, support.user("new"), ChatRequest(message="hi"), "k")
        self.assertEqual((raised.exception.status, raised.exception.code), (403, "AI_POLICY_NOT_ACCEPTED"))

    async def test_switched_off_capabilities_leave_nothing_to_do(self):
        from app.core.problem import ProblemDetailException
        from app.governance.service import GovernanceService
        from app.sessions.chat import ChatRequest

        from app.agent.registry import Persona, registry

        async with self.sessions() as db:
            for capability in registry.all():
                if capability.persona is Persona.LEARNER:
                    await GovernanceService(db).set_enabled(capability.id, False, "ops", "incident")
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await self.service([]).prepare(db, self.learner, ChatRequest(message="hi"), "k")
        self.assertEqual(raised.exception.code, "CAPABILITY_DISABLED")

    async def test_another_users_session_is_not_found(self):
        from app.core.problem import ProblemDetailException
        from app.governance.service import GovernanceService
        from app.sessions.chat import ChatRequest

        prepared, _ = await self.turn(self.service(["xin chào"]))
        await support.grant_credits(self.sessions, "u2")
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u2", 1)
            with self.assertRaises(ProblemDetailException) as raised:
                await self.service([]).prepare(
                    db, support.user("u2"), ChatRequest(message="hi", sessionId=prepared.session_id), "k2"
                )
        self.assertEqual(raised.exception.status, 404)


    async def test_a_course_the_learner_no_longer_takes_is_refused(self):
        from app.core.problem import ProblemDetailException
        from app.sessions.chat import ChatRequest, ChatService
        from app.tools.http import ServiceClient

        def nothing(request):
            return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "unknown"})

        client = ServiceClient(support.FakeExchanger(),
                               transport=httpx.MockTransport(support.course_access(nothing, allowed=False)))
        request = ChatRequest(message="hi", placement="lesson_player", context={"courseId": "c1", "lessonId": "c1-l1"})
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ChatService(self.sessions, client=client).prepare(db, self.learner, request, "k")
        self.assertEqual((raised.exception.status, raised.exception.detail), (404, "Course no longer accessible"))


class ChatIdempotencyTest(ChatTestBase):
    async def test_same_key_replays_without_calling_the_model_again(self):
        service = self.service(["xin chào"])
        prepared, events = await self.turn(service)
        self.assertEqual(events[-1]["event"], "done")
        self.assertEqual((events[-1]["data"]["answer"], events[-1]["data"]["capabilityId"]), ("xin chào", None))

        replayed, again = await self.turn(service, session_id=prepared.session_id)
        self.assertEqual(again[-1]["data"]["answer"], "xin chào")
        self.assertEqual(len(self.seen), 1)

    async def test_same_key_with_another_message_is_refused(self):
        from app.core.problem import ProblemDetailException

        service = self.service(["xin chào"])
        prepared, _ = await self.turn(service)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.turn(service, message="khác", session_id=prepared.session_id)
        self.assertEqual(raised.exception.code, "IDEMPOTENCY_KEY_REUSED")

    async def test_running_turn_blocks_the_session_until_stale(self):
        from app.core.problem import ProblemDetailException
        from app.sessions.chat import ChatRequest
        from app.sessions.entities import AgentTurn
        from app.sessions.runner import TurnRunner

        service = self.service(["một", "hai"])
        first, _ = await self.turn(service)
        async with self.sessions() as db:
            running = await service.prepare(db, self.learner, ChatRequest(message="m", sessionId=first.session_id), "k2")
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await service.prepare(db, self.learner, ChatRequest(message="n", sessionId=first.session_id), "k3")
        self.assertEqual(raised.exception.code, "SESSION_BUSY")

        # Age alone frees nothing: only the runner ends a live turn.
        async with self.sessions() as db:
            row = await db.get(AgentTurn, running.turn_id)
            row.created_at = row.created_at - timedelta(days=1)
            await db.commit()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await service.prepare(db, self.learner, ChatRequest(message="n", sessionId=first.session_id), "k3")
        self.assertEqual(raised.exception.code, "SESSION_BUSY")

        # After a restart the sweep ends the orphaned turn and the session is free again.
        await TurnRunner(self.sessions, service).sweep()
        async with self.sessions() as db:
            await service.prepare(db, self.learner, ChatRequest(message="n", sessionId=first.session_id), "k3")
            self.assertEqual((await db.get(AgentTurn, running.turn_id)).error_code, "INTERRUPTED")


class AgentLoopTest(ChatTestBase):
    async def test_building_a_path_emits_one_action_required_and_a_change_per_phase(self):
        from app.actions.entities import PendingAction

        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_get_course_curriculum", {"course_id": "c1"}),
            ("learning_path_start", {"title": "P", "phases": ["Nền tảng", "Dữ liệu", "Dự án"]}),
            ("learning_path_add_phase", {"phase": "Nền tảng", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}),
            ("learning_path_add_phase", {"phase": "Dữ liệu", "items": [{"courseId": "c1", "lessonId": "c1-l2"}]}),
            ("learning_path_add_phase", {"phase": "Dự án", "items": [{"courseId": "c1", "lessonId": "c1-l3"}]}),
            "Lộ trình đang chờ bạn duyệt.",
        ])
        _, events = await self.turn(service, message="lộ trình python")
        required = [e for e in events if e["event"] == "action_required"]
        changed = [e["data"]["changes"][0] for e in events if e["event"] == "changed"]
        self.assertEqual(len(required), 1)
        self.assertEqual([(c["entity"], c["op"]) for c in changed],
                         [("path_draft", "created")] + [("path_draft", "updated")] * 3)
        self.assertEqual(changed[-1]["keys"], ["c1-l3"])
        async with self.sessions() as db:
            action = await db.get(PendingAction, required[0]["data"]["pendingAction"]["id"])
        self.assertEqual((action.status, action.actor_user_id, action.session_id), ("PENDING", "u1", events[0]["data"]["sessionId"]))
        self.assertIsNone(action.payload["outline"])
        self.assertEqual([i["phase"] for i in action.payload["items"]], ["Nền tảng", "Dữ liệu", "Dự án"])

    async def test_phases_added_in_one_reply_are_all_kept(self):
        from app.actions.entities import PendingAction

        add = "learning_path_add_phase"
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_get_course_curriculum", {"course_id": "c1"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            [(add, {"phase": name, "items": [{"courseId": "c1", "lessonId": f"c1-l{n}"}]})
             for n, name in enumerate(["A", "B", "C"], start=1)],
            "Lộ trình đang chờ bạn duyệt.",
        ])
        _, events = await self.turn(service, message="lộ trình python")
        required = next(e for e in events if e["event"] == "action_required")
        async with self.sessions() as db:
            action = await db.get(PendingAction, required["data"]["pendingAction"]["id"])
        self.assertEqual([i["phase"] for i in action.payload["items"]], ["A", "B", "C"])
        self.assertIsNone(action.payload["outline"])

    async def test_made_up_lesson_is_sent_back_to_the_model(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_get_course_curriculum", {"course_id": "c1"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [{"courseId": "c1", "lessonId": "invented"}]}),
            ("learning_path_add_phase", {"phase": "A", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}),
            ("learning_path_add_phase", {"phase": "B", "items": [{"courseId": "c1", "lessonId": "c1-l2"}]}),
            ("learning_path_add_phase", {"phase": "C", "items": [{"courseId": "c1", "lessonId": "c1-l3"}]}),
            "Chờ duyệt.",
        ])
        _, events = await self.turn(service)
        results = [e["data"]["ok"] for e in events if e["event"] == "tool_result" and e["data"]["name"] == "learning_path_add_phase"]
        self.assertEqual(results, [False, True, True, True])

    async def test_announcing_a_plan_without_tools_is_retried(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.course_search"}),
            "Tôi sẽ tìm khóa học cho bạn.",
            ("learning_search_courses", {"query": "python"}),
            "Đây là các khóa Python.",
        ])
        _, events = await self.turn(service)
        names = [e["event"] for e in events]
        self.assertIn("tool_start", names)
        self.assertIn("text_reset", names)
        self.assertEqual(events[-1]["data"]["answer"], "Đây là các khóa Python.")

    async def test_question_back_to_the_user_is_allowed_without_tools(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            "Bạn muốn học để làm gì?",
        ])
        _, events = await self.turn(service)
        self.assertEqual(events[-1]["event"], "done")

    async def test_lessons_read_but_not_proposed_is_retried(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_get_course_curriculum", {"course_id": "c1"}),
            "Lộ trình: bài 1, bài 2. Bạn muốn thêm gì không?",
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}),
            ("learning_path_add_phase", {"phase": "B", "items": [{"courseId": "c1", "lessonId": "c1-l2"}]}),
            ("learning_path_add_phase", {"phase": "C", "items": [{"courseId": "c1", "lessonId": "c1-l3"}]}),
            "Chờ bạn duyệt.",
        ])
        _, events = await self.turn(service)
        self.assertIn("action_required", [e["event"] for e in events])

    async def test_a_carried_capability_is_not_forced_to_use_its_tools(self):
        prepared, _ = await self.turn(self.service([
            ("select_capability", {"capability_id": "learner.course_search"}),
            ("learning_search_courses", {"query": "python"}),
            "Có khóa Python.",
        ]))
        _, events = await self.turn(self.service(["Khóa đó hợp với người mới."]), message="Khóa vừa rồi hợp với ai",
                                    key="k2", session_id=prepared.session_id)
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", "Khóa đó hợp với người mới."))
        self.assertEqual(events[-1]["data"]["capabilityId"], "learner.course_search")

    async def test_thanks_is_answered_once_and_the_capability_stays(self):
        prepared, _ = await self.turn(self.service([
            ("select_capability", {"capability_id": "learner.course_search"}),
            ("learning_search_courses", {"query": "python"}),
            "Có khóa Python.",
        ]))
        _, events = await self.turn(self.service(["Không có gì!"]), message="cảm ơn bạn nhiều nhé!", key="k2",
                                    session_id=prepared.session_id)
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", "Không có gì!"))
        self.assertEqual(len(self.seen), 1)
        _, events = await self.turn(self.service([("learning_search_courses", {"query": "java"}), "Có khóa Java."]),
                                    message="còn Java", key="k3", session_id=prepared.session_id)
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", "Có khóa Java."))

    async def test_a_follow_up_runs_on_the_model_tier_of_the_carried_capability(self):
        from app.llm.gateway import ModelTier

        tiers = []

        def service(steps):
            chat = self.service(steps)
            chat.model_resolver = lambda tier: tiers.append(tier) or self.model
            return chat

        prepared, _ = await self.turn(service([
            ("select_capability", {"capability_id": "learner.course_search"}),
            ("learning_search_courses", {"query": "python"}),
            "Có khóa Python.",
        ]))
        await self.turn(service([("learning_search_courses", {"query": "java"}), "Có khóa Java."]), message="còn Java",
                        key="k2", session_id=prepared.session_id)
        self.assertEqual(tiers, [ModelTier.DEFAULT, ModelTier.FAST])

    async def test_unknown_capability_is_corrected_not_loaded(self):
        service = self.service([
            ("select_capability", {"capability_id": "admin.metrics"}),
            "Mình không làm được việc đó ở đây.",
        ])
        _, events = await self.turn(service)
        self.assertNotIn("capability_selected", [e["event"] for e in events])
        self.assertIn("Unknown capability", str(self.seen[1][-1].parts[0].content))

    async def test_model_that_never_stops_hits_the_step_limit(self):
        steps = [("select_capability", {"capability_id": "learner.course_search"})]
        steps += [("learning_search_courses", {"query": f"q{i}"}) for i in range(30)]
        service = self.service(steps)
        # a window wide enough that the step limit, not the context budget, ends the turn
        with patch.object(service.windows, "limit", AsyncMock(return_value=200_000)):
            _, events = await self.turn(service)
        self.assertEqual(events[-1]["event"], "error")
        self.assertEqual(events[-1]["data"]["code"], "AGENT_EXECUTION_FAILED")


class CapabilityChoiceTest(ChatTestBase):
    """How the model gets to a capability: preloaded on a one-capability page, an enum of ids elsewhere."""

    def recording_service(self, answers):
        from pydantic_ai.models.function import FunctionModel

        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        self.offered, remaining = [], list(answers)

        self.instructions = []

        async def stream(messages, info):
            self.offered.append({t.name: t for t in info.function_tools})
            self.instructions.append(messages[-1].instructions or "")
            yield remaining.pop(0)

        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: FunctionModel(stream_function=stream))

    async def admin_turn(self, service):
        from app.governance.service import GovernanceService
        from app.sessions.chat import ChatRequest

        admin = support.user("a1", permissions={"assistant.agent.use.admin", "learning.community.moderate.any"}, mfa=True)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("a1", 1)
            await db.commit()
        async with self.sessions() as db:
            prepared = await service.prepare(db, admin, ChatRequest(message="restart learning", placement="admin_moderation"), "k")
        return [event async for event in service.stream(admin, prepared)]

    async def test_single_capability_page_is_preloaded_without_select_capability(self):
        events = await self.admin_turn(self.recording_service(["Không làm được ở đây.", "Không làm được ở đây."]))
        self.assertEqual(events[1]["event"], "capability_selected")
        self.assertEqual(events[1]["data"]["capabilityId"], "admin.moderation_triage")
        self.assertIn("moderation_list_reports", self.offered[0])
        self.assertNotIn("select_capability", self.offered[0])

    async def test_preloaded_page_never_shows_the_capability_id(self):
        # E4B called "admin.moderation_triage" as a tool when the id sat next to the tool names
        await self.admin_turn(self.recording_service(["Không làm được ở đây.", "Không làm được ở đây."]))
        self.assertTrue(self.instructions[0])
        for text in self.instructions:
            self.assertNotIn("admin.moderation_triage", text)
        self.assertIn("Triage content reports", self.instructions[0])

    async def test_preloaded_refusal_is_nudged_once_then_accepted(self):
        events = await self.admin_turn(self.recording_service(["Không làm được ở đây.", "Không làm được ở đây."]))
        # first answer is sent back once (it might be an announced plan), the repeated one is taken
        self.assertEqual(len(self.offered), 2)
        self.assertEqual(events[-1]["event"], "done")
        self.assertEqual(events[-1]["data"]["answer"], "Không làm được ở đây.")

    async def test_page_with_several_capabilities_offers_their_ids_as_an_enum(self):
        _, events = await self.turn(self.recording_service(["Xin chào!"]))
        schema = self.offered[0]["select_capability"].parameters_json_schema
        self.assertEqual(sorted(schema["properties"]["capability_id"]["enum"]),
                         sorted(["learner.progress_coach", "learner.course_search", "learner.learning_path",
                                 "learner.policy_qa", "learner.product_guide"]))
        self.assertNotIn("capability_selected", [e["event"] for e in events])

    def test_loaded_note_names_the_real_tools(self):
        from app.agent.registry import registry
        from app.agent.runtime import loaded_note

        note = loaded_note(registry.get("admin.moderation_triage"))
        self.assertIn("moderation_list_reports", note)
        self.assertIn("admin.moderation_triage itself is not a tool", note)


if __name__ == "__main__":
    unittest.main()
