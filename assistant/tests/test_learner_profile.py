import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ctx(handler):
    from app.agent.deps import PageContext
    from app.tools.http import ServiceClient

    exchanger = support.FakeExchanger()
    deps = SimpleNamespace(user=support.user("u1"), context=PageContext(),
                           client=ServiceClient(exchanger, transport=httpx.MockTransport(handler)))
    return SimpleNamespace(deps=deps), exchanger


def profile(**fields):
    body = {"goal": None, "level": None, "minutesPerDay": None, "contentLanguage": None, "categoryIds": [],
            "personalizationConsent": True, "status": "NONE", "updatedAt": None, **fields}
    return lambda request: httpx.Response(200, json={"success": True, "message": "ok", "data": body})


class LearnerProfileToolTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_answers_come_with_what_they_mean(self):
        from app.capabilities.learner.profile import learner_get_profile
        from app.core.config import settings

        seen = []

        def handler(request):
            seen.append(str(request.url))
            return profile(goal="CAREER_START", level="BEGINNER", minutesPerDay=30, categoryIds=["c1", "c2"],
                           status="COMPLETED")(request)

        context, exchanger = ctx(handler)
        result = await learner_get_profile(context)

        self.assertEqual(result["goal"], {"code": "CAREER_START", "means": "getting a job or changing careers"})
        self.assertEqual((result["level"]["code"], result["minutesPerDay"], result["topicsChosen"]), ("BEGINNER", 30, 2))
        self.assertNotIn("contentLanguage", result)
        self.assertTrue(seen[0].startswith(settings.USER_SERVICE_BASE_URL))
        self.assertTrue(seen[0].endswith("/api/v1/profiles/me/learning-profile"))
        self.assertEqual(exchanger.calls[0][1], "cinx-api")

    async def test_consent_switched_off_withholds_everything(self):
        from app.capabilities.learner.profile import learner_get_profile

        context, _ = ctx(profile(goal="SKILL_UP", level="ADVANCED", personalizationConsent=False, status="COMPLETED"))
        result = await learner_get_profile(context)

        self.assertEqual(set(result), {"personalization", "note"})
        self.assertFalse(result["personalization"])

    async def test_no_answers_says_so(self):
        from app.capabilities.learner.profile import learner_get_profile

        context, _ = ctx(profile())
        self.assertFalse((await learner_get_profile(context))["answered"])

    async def test_a_failing_user_service_is_not_an_error_for_the_model(self):
        from app.capabilities.learner.profile import learner_get_profile

        context, _ = ctx(lambda request: httpx.Response(503, json={"detail": "down"}))
        self.assertFalse((await learner_get_profile(context))["available"])

    def test_coach_and_learning_path_can_read_it(self):
        from app.agent.registry import registry
        import app.capabilities  # noqa: F401

        for capability_id in ("learner.progress_coach", "learner.learning_path"):
            names = set(registry.get(capability_id).toolset.tools)
            self.assertIn("learner_get_profile", names, capability_id)


if __name__ == "__main__":
    unittest.main()
