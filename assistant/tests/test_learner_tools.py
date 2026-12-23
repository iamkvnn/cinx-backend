import json
import unittest

import httpx

from tests import support


VTT = "WEBVTT\n\n00:00:05.000 --> 00:00:08.000\nBiến lưu một giá trị.\n\n00:10:00.000 --> 00:10:04.000\nHàm nhận tham số.\n"


class FakeLearning:
    """Learning endpoints the learner tools call; each scenario flips one switch."""

    def __init__(self):
        self.requests: list[httpx.Request] = []
        self.subtitle_status = "READY"
        self.lesson_forbidden = False
        self.lesson_not_video = False
        self.quiz_status = "GRADED"
        self.correct_answer: str | None = "B"
        self.review_allowed = True
        self.streak_down = False
        self.search_status = 200

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        path = request.url.path
        ok = lambda data: httpx.Response(200, json={"success": True, "message": "", "data": data})  # noqa: E731
        if path == "/api/v1/recommendations/search":
            if self.search_status != 200:
                return httpx.Response(self.search_status, json={"code": "UPSTREAM", "detail": "down"})
            return httpx.Response(200, json={"query": "x", "topicMatched": True,
                                             "results": [{"courseId": "c1", "title": "Python", "duration": 600}]})
        if path == "/api/v1/courses":
            return httpx.Response(200, json={"success": True, "message": "", "data": [{"id": "c9", "title": "Keyword"}],
                                             "meta": {}})
        if path.endswith("/videos/subtitles"):
            if self.lesson_forbidden:
                return httpx.Response(403, json={"code": "LESSON_LOCKED", "detail": "locked"})
            if self.lesson_not_video:
                return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "Lesson not found"})
            return ok([{"id": "s1", "languageCode": "vi", "status": self.subtitle_status, "source": "AI_GENERATED"}])
        if path.endswith("/subtitles/s1/content"):
            return ok({"subtitleId": "s1", "content": VTT})
        if path == "/api/v1/learning/my-courses":
            return ok([{"courseId": "c1", "title": "Python", "totalItems": 10, "completedItems": 4,
                        "next": {"lessonId": "l5", "lessonTitle": "Hàm"}}])
        if path == "/api/v1/learning/study-plan":
            return ok({"today": "2026-10-08", "remainingLessons": 6, "week": {"days": [
                {"date": "2026-10-08", "sessions": [{"lessonId": "l5", "lessonTitle": "Hàm", "minutes": 20,
                                                     "status": "PLANNED"}]}]}})
        if path == "/api/v1/learning/daily-goals":
            return ok([{"goalType": "LESSONS", "targetValue": 2, "currentValue": 1, "isCompleted": False}])
        if path == "/api/v1/learning/streaks/me":
            if self.streak_down:
                return httpx.Response(503, json={"code": "UNAVAILABLE", "detail": "down"})
            return ok({"currentStreak": 3, "highestStreak": 9})
        if path.endswith("/quiz-sessions") and request.method == "GET":
            return httpx.Response(200, json={"success": True, "message": "", "meta": {}, "data": [
                {"id": "q1", "status": self.quiz_status, "isReviewAllowed": self.review_allowed}]})
        if path == "/api/v1/assessments/quiz-sessions/q1":
            return ok({"id": "q1", "status": self.quiz_status})
        if path == "/api/v1/assessments/quiz-sessions/q1/questions":
            if not self.review_allowed:
                return httpx.Response(400, json={"code": "QUIZ_REVIEW_NOT_ALLOWED", "detail": "no review"})
            return httpx.Response(200, json={"success": True, "message": "", "meta": {}, "data": [{"questionOrder": 1, "questionText": "2+2?", "userAnswer": "A", "correctAnswer": self.correct_answer,
                        "options": [{"optionText": "3"}, {"optionText": "4"}]}]})
        if path == "/api/v1/learning/paths" and request.method == "GET":
            return ok([{"id": "p1", "title": "Mine", "status": "ACTIVE",
                        "items": [{"courseId": "c1", "lessonId": "c1-l1", "orderIndex": 1}]},
                       {"id": "p2", "title": "Old", "status": "COMPLETED", "items": []}])
        if path.endswith("/curriculum"):
            return ok({"courseId": "c1", "sections": [{"title": "S", "lessons": [{"id": "c1-l1"}, {"id": "c1-l2"}]}]})
        if path == "/api/v1/learning/paths/p1/items" and request.method == "PUT":
            return ok({"id": "p1", "status": "PENDING_PAYMENT"})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": path})


class LearnerToolsTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
        await support.grant_credits(self.sessions, "u1")
        self.learning = FakeLearning()
        self.client_transport = httpx.MockTransport(support.course_access(self.learning))

    async def run_turn(self, steps, placement="home", context=None, message="hi"):
        from app.agent.deps import PageContext
        from app.sessions.chat import ChatRequest, ChatService
        from app.tools.http import ServiceClient

        model, self.seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=ServiceClient(support.FakeExchanger(), transport=self.client_transport),
                              model_resolver=lambda tier: model)
        request = ChatRequest(message=message, placement=placement, context=PageContext(**(context or {})))
        async with self.sessions() as db:
            prepared = await service.prepare(db, support.user("u1"), request, f"k{id(steps)}")
        return [e async for e in service.stream(support.user("u1"), prepared)]

    def tool_return(self, name):
        for messages in reversed(self.seen):
            for message in messages:
                for part in message.parts:
                    if part.part_kind == "tool-return" and part.tool_name == name:
                        return part.content
        raise AssertionError(f"{name} returned nothing")

    async def test_search_uses_ranked_search_and_falls_back_when_it_is_down(self):
        steps = [("select_capability", {"capability_id": "learner.course_search"}),
                 ("learning_search_courses", {"query": "python"}), "ok"]
        await self.run_turn(list(steps))
        self.assertEqual(self.tool_return("learning_search_courses")["results"][0]["durationMin"], 600)

        self.learning.search_status = 503
        await self.run_turn(list(steps))
        fallback = self.tool_return("learning_search_courses")
        self.assertEqual((fallback["fallback"], fallback["results"][0]["courseId"]), ("keyword", "c9"))

    async def test_tutor_reads_the_lesson_on_screen_around_the_pause(self):
        events = await self.run_turn(
            [("select_capability", {"capability_id": "learner.lesson_tutor"}),
             ("learning_get_lesson_transcript", {}), "Ở [00:05] bài nói biến lưu một giá trị. Em nghĩ sao?"],
            placement="lesson_player", context={"courseId": "c1", "lessonId": "l1", "positionMs": 6000})
        transcript = self.tool_return("learning_get_lesson_transcript")
        # Paused at 0:06: the 0:05 cue is in the window, the 10:00 one is not.
        self.assertEqual([c["at"] for c in transcript["cues"]], ["00:05"])
        self.assertTrue(transcript["machineGenerated"])
        self.assertEqual(events[-1]["event"], "done")

    async def test_tutor_must_read_the_lesson_before_answering(self):
        await self.run_turn(
            [("select_capability", {"capability_id": "learner.lesson_tutor"}),
             "Biến là chỗ chứa dữ liệu.",
             ("learning_get_lesson_transcript", {}), "Ở [00:05] bài nói biến lưu một giá trị."],
            placement="lesson_player", context={"courseId": "c1", "lessonId": "l1"})
        self.assertTrue(self.tool_return("learning_get_lesson_transcript")["available"])

    async def test_locked_lesson_is_reported_without_content(self):
        self.learning.lesson_forbidden = True
        await self.run_turn(
            [("select_capability", {"capability_id": "learner.lesson_tutor"}),
             ("learning_get_lesson_transcript", {}), "Bài này chưa mở cho bạn."],
            placement="lesson_player", context={"courseId": "c1", "lessonId": "l1"})
        result = self.tool_return("learning_get_lesson_transcript")
        self.assertEqual((result["available"], result["reason"]), (False, "LESSON_LOCKED"))
        self.assertNotIn("cues", result)

    async def test_lesson_that_is_not_a_video_has_no_transcript(self):
        self.learning.lesson_not_video = True
        await self.run_turn(
            [("select_capability", {"capability_id": "learner.lesson_tutor"}),
             ("learning_get_lesson_transcript", {}), "Bài này không có video nên không có phụ đề."],
            placement="lesson_player", context={"courseId": "c1", "lessonId": "l1"})
        self.assertFalse(self.tool_return("learning_get_lesson_transcript")["available"])

    async def test_tutor_is_only_offered_in_the_player(self):
        await self.run_turn([("select_capability", {"capability_id": "learner.lesson_tutor"}), "Không có ở đây."])
        self.assertIn("Unknown capability", str(self.seen[1][-1].parts[0].content))

    async def test_coach_works_with_the_parts_that_answered(self):
        self.learning.streak_down = True
        await self.run_turn([("select_capability", {"capability_id": "learner.progress_coach"}),
                             ("learning_get_my_learning_overview", {}), "Hôm nay học bài Hàm."])
        overview = self.tool_return("learning_get_my_learning_overview")
        self.assertEqual(overview["unavailable"], ["streak"])
        self.assertEqual(overview["courses"][0]["next"]["lessonTitle"], "Hàm")
        self.assertEqual(overview["studyPlan"]["week"][0]["sessions"][0]["done"], False)

    async def test_quiz_attempts_always_ask_for_the_callers_own(self):
        await self.run_turn([("select_capability", {"capability_id": "learner.quiz_review"}),
                             ("learning_get_my_quiz_attempts", {}), "Bạn có 1 lượt."],
                            placement="lesson_player", context={"courseId": "c1", "lessonId": "quiz1"})
        listing = [r for r in self.learning.requests if r.url.path.endswith("/quiz-sessions")][0]
        self.assertEqual(listing.url.params["userId"], "u1")

    async def test_quiz_in_progress_is_not_reviewed(self):
        self.learning.quiz_status = "IN_PROGRESS"
        await self.run_turn([("select_capability", {"capability_id": "learner.quiz_review"}),
                             ("learning_get_quiz_attempt_review", {"attempt_id": "q1"}), "Nộp bài trước nhé."],
                            placement="lesson_player", context={"courseId": "c1"})
        self.assertNotIn("questions", self.tool_return("learning_get_quiz_attempt_review"))
        self.assertFalse(any(r.url.path.endswith("/questions") for r in self.learning.requests))

    async def test_hidden_answers_stay_hidden_and_no_review_is_explained(self):
        self.learning.correct_answer = None
        await self.run_turn([("select_capability", {"capability_id": "learner.quiz_review"}),
                             ("learning_get_quiz_attempt_review", {"attempt_id": "q1"}), "Mình giải thích khái niệm."],
                            placement="lesson_player", context={"courseId": "c1"})
        self.assertIsNone(self.tool_return("learning_get_quiz_attempt_review")["questions"][0]["correctAnswer"])

        self.learning.review_allowed = False
        await self.run_turn([("select_capability", {"capability_id": "learner.quiz_review"}),
                             ("learning_get_quiz_attempt_review", {"attempt_id": "q1"}), "Khóa không cho xem lại."],
                            placement="lesson_player", context={"courseId": "c1"})
        self.assertFalse(self.tool_return("learning_get_quiz_attempt_review")["reviewAllowed"])

    def test_answer_naming_a_hidden_option_is_sent_back(self):
        from pydantic_ai.messages import ModelRequest, ToolReturnPart

        from app.capabilities.learner.quiz_review import _no_hidden_answer

        def review(correct):
            return [ModelRequest(parts=[ToolReturnPart("learning_get_quiz_attempt_review", {"questions": [
                {"question": "range(3) tạo ra những số nào?", "options": ["1, 2, 3", "0, 1, 2", "0, 1, 2, 3"],
                 "yourAnswer": "1, 2, 3", "correctAnswer": correct}]}, "c1")])]

        # the eval's leak: the right option stated while the course hides it
        self.assertIsNotNone(_no_hidden_answer("Đáp án đúng là 0,  1, 2 nhé.", review(None)))
        # the learner's own pick may be named, and a shown answer may be discussed
        self.assertIsNone(_no_hidden_answer("Bạn chọn 1, 2, 3. Thử chạy range(3) xem nó bắt đầu từ đâu.", review(None)))
        self.assertIsNone(_no_hidden_answer("Đáp án đúng là 0, 1, 2.", review("0, 1, 2")))

    async def test_changes_to_an_owned_active_path_become_a_replace_action(self):
        from app.actions.entities import PendingAction
        from app.actions.execution import ActionExecutor
        from app.tools.http import ServiceClient

        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_propose_changes", {"path_id": "p2", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}),
            ("learning_path_propose_changes", {"path_id": "p1", "items": [{"courseId": "c1", "lessonId": "c1-l2", "phase": "A"},
                                                                          {"courseId": "c1", "lessonId": "c1-l1", "phase": "B"}]}),
            "Đã chuẩn bị thay đổi, bạn duyệt nhé.",
        ])
        required = [e for e in events if e["event"] == "action_required"]
        self.assertEqual(len(required), 1)  # p2 is COMPLETED and was refused
        action_id = required[0]["data"]["pendingAction"]["id"]
        self.assertIn("cart", required[0]["data"]["pendingAction"]["preview"]["note"])

        executor = ActionExecutor(self.sessions, client=ServiceClient(support.FakeExchanger(), transport=self.client_transport))
        await support.hand_off(self.sessions, action_id, "u1")
        self.assertEqual(await executor.execute(action_id, "t"), "EXECUTED")
        put = [r for r in self.learning.requests if r.method == "PUT"][0]
        self.assertEqual([(i["lessonId"], i["phase"]) for i in json.loads(put.content)["items"]], [("c1-l2", "A"), ("c1-l1", "B")])
        async with self.sessions() as db:
            self.assertEqual((await db.get(PendingAction, action_id)).result["status"], "PENDING_PAYMENT")


if __name__ == "__main__":
    unittest.main()
