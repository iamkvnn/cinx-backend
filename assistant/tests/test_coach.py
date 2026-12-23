import json
import unittest

import httpx
from sqlalchemy import select

from tests import support
from app.agent.turns import sent_back


PLAN = {
    "source": "COURSES", "minutesPerDay": 30, "freeDays": [1, 3, 5], "finishDate": "2026-10-30",
    "courses": [{"courseId": "c1", "title": "Python"}],
    "today": "2026-10-08", "remainingLessons": 6,
    "week": {"days": [{"date": "2026-10-08", "sessions": [
        {"courseId": "c1", "courseTitle": "Python", "lessonId": "l6", "lessonTitle": "Vòng lặp", "minutes": 20,
         "status": "PLANNED"}]}]},
}


class FakeLearning:
    """The learning endpoints the coach calls; `has_plan` switches between an existing plan and none."""

    def __init__(self):
        self.requests: list[httpx.Request] = []
        self.has_plan = True

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        path = request.url.path
        ok = lambda data: httpx.Response(200, json={"success": True, "message": "", "data": data})  # noqa: E731
        if path == "/api/v1/learning/my-courses":
            return ok([{"courseId": "c1", "title": "Python", "totalItems": 10, "completedItems": 4,
                        "next": {"lessonId": "l5", "lessonTitle": "Hàm"}},
                       {"courseId": "c2", "title": "SQL", "totalItems": 8, "completedItems": 0}])
        if path == "/api/v1/learning/study-plan/preview":
            return ok({"finishDate": "2026-11-20", "remainingMinutes": 300, "remainingLessons": 14})
        if path == "/api/v1/learning/study-plan":
            if request.method == "PUT":
                return ok({**PLAN, **json.loads(request.content), "finishDate": "2026-11-20"})
            if not self.has_plan:
                return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "No study plan"})
            return ok(PLAN)
        if path == "/api/v1/learning/daily-goals":
            return ok([])
        if path == "/api/v1/learning/streaks/me":
            return ok({"currentStreak": 2, "highestStreak": 5})
        if path.endswith("/curriculum"):
            return ok({"courseId": "c2", "sections": [{"title": "S", "lessons": [{"id": "c2-l1", "title": "SELECT"}]}]})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": path})


class CoachTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
        await support.grant_credits(self.sessions, "u1")
        self.learning = FakeLearning()

    def client(self):
        from app.tools.http import ServiceClient

        return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(self.learning))

    async def run_turn(self, steps):
        from app.agent.deps import PageContext
        from app.sessions.chat import ChatRequest, ChatService

        model, self.seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=self.client(), model_resolver=lambda tier: model)
        request = ChatRequest(message="hi", placement="home", context=PageContext())
        async with self.sessions() as db:
            prepared = await service.prepare(db, support.user("u1"), request, f"k{id(steps)}")
        return [e async for e in service.stream(support.user("u1"), prepared)]

    def retries(self, name):
        # the last prompt holds the whole run; earlier ones repeat its prefix
        return [part.content for message in self.seen[-1] for part in message.parts
                if sent_back(part) and part.tool_name == name]

    async def test_overview_keeps_course_ids_and_reads_no_plan_as_none(self):
        await self.run_turn([("select_capability", {"capability_id": "learner.progress_coach"}),
                             ("learning_get_my_learning_overview", {}), "ok"])
        overview = self.seen[-1][-1].parts[0].content
        session = overview["studyPlan"]["week"][0]["sessions"][0]
        self.assertEqual((session["courseId"], session["lessonId"]), ("c1", "l6"))
        self.assertEqual(overview["studyPlan"]["minutesPerDay"], 30)

        self.learning.has_plan = False
        await self.run_turn([("select_capability", {"capability_id": "learner.progress_coach"}),
                             ("learning_get_my_learning_overview", {}), "ok"])
        overview = self.seen[-1][-1].parts[0].content
        self.assertIsNone(overview["studyPlan"])
        self.assertEqual(overview["unavailable"], [])

    async def test_suggestion_only_names_a_lesson_read_this_turn_and_is_kept_for_replay(self):
        from app.sessions.entities import AgentTurn

        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.progress_coach"}),
            ("coach_suggest_lesson", {"course_id": "c1", "lesson_id": "l5"}),
            ("learning_get_my_learning_overview", {}),
            ("coach_suggest_lesson", {"course_id": "c1", "lesson_id": "made-up"}),
            ("coach_suggest_lesson", {"course_id": "c1", "lesson_id": "l6"}),
            "Học bài Vòng lặp nhé.",
        ])
        self.assertEqual(len(self.retries("coach_suggest_lesson")), 2)
        suggestions = [e["data"] for e in events if e["event"] == "lesson_suggestion"]
        self.assertEqual(suggestions, [{"courseId": "c1", "lessonId": "l6", "courseTitle": "Python",
                                        "lessonTitle": "Vòng lặp"}])
        async with self.sessions() as db:
            turn = (await db.scalars(select(AgentTurn))).one()
        self.assertIn("lesson_suggestion", [e["event"] for e in turn.events])

    async def test_suggestion_accepts_a_curriculum_lesson(self):
        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.progress_coach"}),
            ("learning_get_my_learning_overview", {}),
            ("learning_get_course_curriculum", {"course_id": "c2"}),
            ("coach_suggest_lesson", {"course_id": "c2", "lesson_id": "c2-l1"}),
            "Bắt đầu SQL với bài SELECT.",
        ])
        suggestion = next(e["data"] for e in events if e["event"] == "lesson_suggestion")
        self.assertEqual((suggestion["courseTitle"], suggestion["lessonTitle"]), ("SQL", "SELECT"))

    async def test_plan_outside_learnings_limits_is_not_proposed(self):
        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.progress_coach"}),
            ("learning_get_my_learning_overview", {}),
            ("study_plan_propose", {"source": "COURSES", "free_days": [1, 8], "minutes_per_day": 10,
                                    "course_ids": ["c1"]}),
            ("study_plan_propose", {"source": "COURSES", "free_days": [1], "minutes_per_day": 30}),
            "Cho mình biết ngày rảnh nhé.",
        ])
        retries = self.retries("study_plan_propose")
        self.assertEqual(len(retries), 2)
        self.assertIn("minutesPerDay", retries[0])
        self.assertIn("courseIds", retries[1])
        self.assertNotIn("action_required", [e["event"] for e in events])
        self.assertFalse([r for r in self.learning.requests if r.method != "GET"])

    async def test_plan_proposal_shows_old_and_new_and_executes_one_put(self):
        from app.actions.execution import ActionExecutor

        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.progress_coach"}),
            ("learning_get_my_learning_overview", {}),
            ("study_plan_propose", {"source": "COURSES", "free_days": [6, 2, 2], "minutes_per_day": 45,
                                    "course_ids": ["c2", "c1"]}),
            "Bản lịch mới đang chờ bạn duyệt.",
        ])
        proposed = next(e["data"]["pendingAction"] for e in events if e["event"] == "action_required")
        self.assertEqual(proposed["type"], "study_plan.replace")
        preview = proposed["preview"]
        self.assertTrue(preview["resetsBaseline"])
        self.assertEqual(preview["current"]["finishDate"], "2026-10-30")
        self.assertEqual(preview["proposed"]["freeDays"], [2, 6])
        self.assertEqual(preview["proposed"]["finishDate"], "2026-11-20")
        self.assertEqual([c["title"] for c in preview["proposed"]["courses"]], ["SQL", "Python"])

        self.learning.requests.clear()
        executor = ActionExecutor(self.sessions, client=self.client())
        await support.hand_off(self.sessions, proposed["id"], "u1")
        self.assertEqual(await executor.execute(proposed["id"], "approver-token"), "EXECUTED")
        [put] = self.learning.requests
        self.assertEqual((put.method, put.url.path), ("PUT", "/api/v1/learning/study-plan"))
        self.assertEqual(json.loads(put.content),
                         {"source": "COURSES", "courseIds": ["c2", "c1"], "freeDays": [2, 6], "minutesPerDay": 45})
        self.assertEqual(put.headers["idempotency-key"], f"assistant-action:{proposed['id']}:v1")

    async def test_a_first_plan_says_it_creates_rather_than_replaces(self):
        self.learning.has_plan = False
        events = await self.run_turn([
            ("select_capability", {"capability_id": "learner.progress_coach"}),
            ("learning_get_my_learning_overview", {}),
            ("study_plan_propose", {"source": "PATH", "free_days": [1, 2, 3, 4, 5], "minutes_per_day": 30,
                                    "course_ids": ["c1"]}),
            "Đang chờ bạn duyệt.",
        ])
        preview = next(e["data"]["pendingAction"]["preview"] for e in events if e["event"] == "action_required")
        self.assertEqual((preview["current"], preview["resetsBaseline"]), (None, False))
        self.assertEqual(preview["proposed"]["courses"], [])

    async def test_coach_reads_the_learners_paths_so_it_can_link_one(self):
        from app.capabilities.learner.coach import toolset

        self.assertIn("learning_get_my_paths", toolset.tools)
