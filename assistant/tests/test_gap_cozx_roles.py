import json
import unittest
from types import SimpleNamespace

import httpx
from pydantic_ai import ModelRetry

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "ok", "data": data})


def client(handler):
    from app.tools.http import ServiceClient

    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))


class StudioWritesArePendingTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        import app.capabilities  # noqa: F401
        from app.agent.registry import registry

        self.sessions = await support.memory_store(self)
        self.requests: list[tuple[str, str]] = []

        def handler(request):
            self.requests.append((request.method, request.url.path))
            return ok({"id": "x"})

        self.client = client(handler)
        self.capability = registry.get("instructor.course_author")

    # TC-AI-09-01
    async def test_an_outline_from_the_studio_is_a_pending_proposal_and_writes_nothing(self):
        from app.actions.entities import PendingAction
        from app.actions.service import ActionService
        from app.agent.deps import PageContext
        from app.capabilities.instructor.course_author import OutlineSection, course_propose_outline

        user = support.user("i1")
        section = OutlineSection.model_validate({"title": "Bắt đầu", "lessons": [{"title": "Giới thiệu", "lessonType": "VIDEO"}]})
        async with self.sessions() as db:
            service = ActionService(db)

            async def propose(type_id, payload):
                action = await service.propose(
                    type_id=type_id, payload=payload, actor=user, persona="instructor",
                    capability_id=self.capability.id, allowed_types=self.capability.action_types, session_id=None,
                )
                return {"id": action.id, "status": action.status}

            ctx = SimpleNamespace(deps=SimpleNamespace(user=user, client=self.client, context=PageContext(courseId="c1"),
                                                       propose=propose))
            result = await course_propose_outline(ctx, [section], [])
        async with self.sessions() as db:
            row = await db.get(PendingAction, result["id"])
        self.assertEqual((result["status"], row.type, row.status), ("PENDING", "course.add_outline", "PENDING"))
        self.assertEqual({method for method, _ in self.requests}, {"GET"},
                         "a proposal must not write to learning before the instructor approves")

    async def _outline(self, draft, curriculum):
        from app.agent.deps import PageContext
        from app.capabilities.instructor.course_author import OutlineSection, course_propose_outline

        proposed = []

        async def propose(type_id, payload):
            proposed.append(payload)
            return {"status": "PENDING"}

        http = client(lambda request: ok(curriculum if request.url.path.endswith("/curriculum") else draft))
        section = OutlineSection.model_validate({"title": "Bắt đầu", "lessons": [{"title": "Giới thiệu ", "lessonType": "VIDEO"}]})
        ctx = SimpleNamespace(deps=SimpleNamespace(user=support.user("i1"), client=http,
                                                   context=PageContext(courseId="c1"), propose=propose))
        return await course_propose_outline(ctx, [section], []), proposed

    async def test_a_course_waiting_for_review_gets_no_card(self):
        result, proposed = await self._outline({"publishStatus": "WAITING_APPROVAL"}, {"sections": []})
        self.assertIn("COURSE_WAITING_APPROVAL", result["error"])
        self.assertEqual(proposed, [])

    async def test_an_outline_that_repeats_the_curriculum_is_refused(self):
        with self.assertRaises(ModelRetry) as refused:
            await self._outline({"publishStatus": "DRAFT"}, {"sections": [
                {"id": "s1", "title": "Mở đầu", "lessons": [{"id": "l1", "title": "giới thiệu", "lessonType": "VIDEO"}]}]})
        self.assertIn("giới thiệu", str(refused.exception).lower())


class ClassInsightsAggregatesTest(unittest.IsolatedAsyncioTestCase):
    # TC-AI-09-02
    async def test_class_insights_carry_only_aggregates_and_no_learner_identity(self):
        from app.capabilities.instructor.insights import learning_course_insights
        from app.agent.deps import PageContext

        def handler(request):
            path = request.url.path
            if path.endswith("/lesson-reach"):
                return ok([{"lessonId": "l1", "title": "Intro", "completedCount": 40, "percent": 80, "questionCount": 2,
                            "learnerName": "Nguyen Van An", "learnerId": "u-77", "topLearners": ["Lan"]}])
            if path.endswith("/quizzes"):
                return ok([{"lessonId": "q1", "title": "Quiz", "questionCount": 5, "attempts": 30, "learnersAttempted": 20,
                            "averageScore": 61.5, "passRate": 0.6, "learnerName": "Tran Binh"}])
            if "engagement" in path:
                return ok({"activeLearnersInRange": 12, "totalLearningSeconds": 3600, "averageProgressPercent": 44,
                           "completionRate": 0.2, "learners": [{"name": "Hoa"}], "ranking": ["Hoa"]})
            return ok({"questionsInRange": 3, "answersInRange": 2, "unansweredQuestionCount": 1,
                       "instructorAnswerRate": 0.5, "topAskers": ["Minh"]})

        ctx = SimpleNamespace(deps=SimpleNamespace(user=support.user("i1"), client=client(handler),
                                                   context=PageContext(courseId="c1")))
        result = await learning_course_insights(ctx)
        self.assertEqual(result["engagement"], {"activeLearnersInRange": 12, "totalLearningSeconds": 3600,
                                                "averageProgressPercent": 44, "completionRate": 0.2})
        dumped = json.dumps(result, ensure_ascii=False)
        for name in ("Nguyen Van An", "u-77", "Lan", "Tran Binh", "Hoa", "Minh"):
            self.assertNotIn(name, dumped)


class AdminCopilotReadsOnlyTest(unittest.TestCase):
    # TC-AI-10-01
    def test_course_review_and_moderation_never_decide_hide_or_delete(self):
        import app.capabilities  # noqa: F401
        from app.agent.persona import Placement
        from app.agent.registry import Persona, registry
        from app.capabilities.admin.course_review import REVIEW
        from app.capabilities.admin.moderation import MODERATE

        permissions = frozenset({"assistant.agent.use.admin", REVIEW, MODERATE})
        moderation = {c.id for c in registry.available(Persona.ADMIN, Placement.ADMIN_MODERATION.value, permissions, frozenset())}
        self.assertEqual(moderation, {"admin.moderation_triage", "admin.product_guide"})
        for capability_id in ("admin.course_review", "admin.moderation_triage"):
            capability = registry.get(capability_id)
            with self.subTest(capability=capability_id):
                self.assertEqual(capability.action_types, frozenset())
                for name in capability.toolset.tools:
                    self.assertFalse(any(verb in name for verb in ("approve", "reject", "hide", "delete", "remove", "dismiss", "ban")),
                                     name)


class MetricsFixedQueriesTest(unittest.TestCase):
    # TC-AI-10-02
    def test_metrics_answers_only_through_its_fixed_tools_with_no_free_query_input(self):
        import app.capabilities  # noqa: F401
        from app.agent.registry import registry

        capability = registry.get("admin.metrics")
        self.assertEqual(set(capability.toolset.tools), {"metrics_platform_overview", "metrics_finance_overview",
                                                         "metrics_course_statistics", "metrics_course_engagement",
                                                         "metrics_period_overview"})
        self.assertEqual(capability.action_types, frozenset())
        for name, tool in capability.toolset.tools.items():
            properties = set(tool.function_schema.json_schema.get("properties", {}))
            self.assertFalse(properties & {"query", "sql", "statement", "table", "where"}, name)


if __name__ == "__main__":
    unittest.main()
