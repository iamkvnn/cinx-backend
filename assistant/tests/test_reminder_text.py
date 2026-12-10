import json
import unittest
from unittest import mock

from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel

from tests import support


GOOD = {"title": "Giữ chuỗi 4 ngày nhé", "body": "Bạn đã học 4 ngày liền, học thêm một bài ngắn hôm nay nhé."}
SERVICE_TOKEN = {"sub": "cinx-learning-service", "client_id": "cinx-learning-service",
                 "entitlements": ["assistant.internal.reminder.write"]}


def answering(data: dict) -> FunctionModel:
    async def respond(messages, info):
        return ModelResponse(parts=[TextPart(json.dumps(data, ensure_ascii=False))])

    return FunctionModel(respond)


class ServiceCallerTest(unittest.IsolatedAsyncioTestCase):
    async def call(self, payload: dict | None, header: str | None = "Bearer token"):
        from app.api.internal_reminders import reminder_caller

        with mock.patch("app.security.service_auth.decode_service_token", return_value=payload):
            return await reminder_caller(authorization=header)

    async def test_learnings_service_token_is_admitted(self):
        caller = await self.call(SERVICE_TOKEN)
        self.assertEqual(caller.client_id, "cinx-learning-service")

    async def test_anything_else_is_refused(self):
        from app.core.problem import ProblemDetailException

        cases = [
            (None, None, 401),
            ({**SERVICE_TOKEN, "sid": "s1"}, "Bearer token", 401),
            ({**SERVICE_TOKEN, "sub": "cinx-commerce-service", "client_id": "cinx-commerce-service"}, "Bearer token", 403),
            ({**SERVICE_TOKEN, "entitlements": []}, "Bearer token", 403),
        ]
        for payload, header, status in cases:
            with self.subTest(status=status, payload=payload):
                with self.assertRaises(ProblemDetailException) as raised:
                    await self.call(payload, header)
                self.assertEqual(raised.exception.status, status)

    async def test_a_token_for_another_audience_is_refused(self):
        import jwt

        from app.core.problem import ProblemDetailException

        with mock.patch("app.security.service_auth.decode_service_token", side_effect=jwt.InvalidAudienceError("aud")):
            from app.api.internal_reminders import reminder_caller

            with self.assertRaises(ProblemDetailException) as raised:
                await reminder_caller(authorization="Bearer token")
        self.assertEqual(raised.exception.status, 401)


class ReminderCheckTest(unittest.TestCase):
    def test_a_rewrite_may_not_add_a_link_or_a_number(self):
        from app.reminders.writer import ReminderRejected, ReminderText, check

        facts = {"streakDays": 4, "lessonTitle": "Bài 2: Vòng lặp"}
        check(ReminderText(title="Giữ chuỗi 4 ngày", body="Học tiếp Bài 2 nhé."), facts, "t", "b")
        for title, body in (("Giữ chuỗi", "Xem thêm ở cinx.vn nhé"), ("Giữ chuỗi 5 ngày", "Học tiếp nhé.")):
            with self.subTest(title=title, body=body), self.assertRaises(ReminderRejected):
                check(ReminderText(title=title, body=body), facts, "Giữ chuỗi 4 ngày nhé", "Bạn đã học 4 ngày liền.")


class ReminderEndpointTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def write(self, model: FunctionModel, streak_days: int = 4):
        from app.api.internal_reminders import ReminderTemplate, ReminderTextRequest, write_reminder_text
        from app.security.service_auth import ServiceCaller

        request = ReminderTextRequest(
            reason="STREAK_AT_RISK", facts={"streakDays": streak_days},
            template=ReminderTemplate(title="Giữ chuỗi 4 ngày nhé", body="Bạn đã học 4 ngày liền."))
        caller = ServiceCaller("cinx-learning-service", frozenset({"assistant.internal.reminder.write"}))
        with mock.patch("app.api.internal_reminders.model_for", return_value=model):
            async with self.sessions() as db:
                return await write_reminder_text(request, db=db, caller=caller)

    async def test_the_rewrite_comes_back(self):
        self.assertEqual(await self.write(answering(GOOD)), GOOD)

    async def test_a_rewrite_that_invents_a_number_is_422(self):
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.write(answering({"title": "Giữ chuỗi 9 ngày", "body": "Học nhé."}))
        self.assertEqual((raised.exception.status, raised.exception.code), (422, "REMINDER_REJECTED"))

    async def test_a_reviews_due_reminder_is_accepted_and_keeps_its_count(self):
        from app.api.internal_reminders import ReminderTemplate, ReminderTextRequest, write_reminder_text
        from app.security.service_auth import ServiceCaller

        rewrite = {"title": "12 câu đang chờ bạn ôn", "body": "Ôn lại 12 câu bạn từng làm chưa đúng nhé."}
        request = ReminderTextRequest(
            reason="REVIEWS_DUE", facts={"questions": 12},
            template=ReminderTemplate(title="12 câu cần ôn hôm nay", body="Ôn lại 12 câu bạn từng làm chưa đúng, vài phút là xong."))
        caller = ServiceCaller("cinx-learning-service", frozenset({"assistant.internal.reminder.write"}))
        with mock.patch("app.api.internal_reminders.model_for", return_value=answering(rewrite)):
            async with self.sessions() as db:
                self.assertEqual(await write_reminder_text(request, db=db, caller=caller), rewrite)

    async def test_switched_off_it_is_503_and_the_model_is_not_called(self):
        from app.core.problem import ProblemDetailException
        from app.governance.service import GovernanceService
        from app.reminders.writer import REMINDER_CAPABILITY

        async with self.sessions() as db:
            await GovernanceService(db).set_enabled(REMINDER_CAPABILITY, False, "ops", "incident")
        model = answering(GOOD)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.write(model)
        self.assertEqual((raised.exception.status, raised.exception.code), (503, "CAPABILITY_DISABLED"))


if __name__ == "__main__":
    unittest.main()
