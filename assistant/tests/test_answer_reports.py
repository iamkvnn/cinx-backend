from datetime import datetime, timedelta, timezone

from tests import support
from tests.test_chat import ChatTestBase


ADMIN = support.user("admin-1", permissions={"assistant.capability.manage.any"})


class AnswerReportTest(ChatTestBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        from app.sessions.chat import ChatRequest

        service = self.service([("learning_get_lesson_transcript", {}), "Bạn thử xem range dừng ở đâu?"])
        request = ChatRequest(message="Gợi ý giúp mình", placement="lesson_player", mode="GIVE_HINT",
                              context={"courseId": "c1", "lessonId": "c1-l1"})
        async with self.sessions() as db:
            self.prepared = await service.prepare(db, self.learner, request, "k1")
        [event async for event in service.stream(self.learner, self.prepared)]

    async def report(self, user=None, reason="WRONG_CONTENT", note=None, turn_id=None):
        from app.reports.service import AnswerReportService

        async with self.sessions() as db:
            return await AnswerReportService(db).report(user or self.learner, turn_id or self.prepared.turn_id, reason, note)

    async def test_a_report_keeps_a_copy_of_the_turn(self):
        report = await self.report(note="Sai mốc thời gian")
        self.assertEqual((report.user_message, report.answer), ("Gợi ý giúp mình", "Bạn thử xem range dừng ở đâu?"))
        self.assertEqual((report.capability_id, report.mode, report.course_id, report.lesson_id),
                         ("learner.lesson_tutor", "GIVE_HINT", "c1", "c1-l1"))
        self.assertEqual((report.status, report.note), ("OPEN", "Sai mốc thời gian"))

    async def test_another_learners_answer_reads_as_missing(self):
        from app.core.problem import ProblemDetailException

        for turn_id, user in ((self.prepared.turn_id, support.user("u2")), ("no-such-turn", self.learner)):
            with self.assertRaises(ProblemDetailException) as raised:
                await self.report(user=user, turn_id=turn_id)
            self.assertEqual(raised.exception.status, 404)

    async def test_reporting_again_replaces_the_report_and_reopens_it(self):
        from sqlalchemy import func, select

        from app.reports.entities import AnswerReport
        from app.reports.service import AnswerReportService

        first = await self.report()
        async with self.sessions() as db:
            await AnswerReportService(db).review(first.id, "DISMISSED", ADMIN)
        second = await self.report(reason="WRONG_CITATION", note="phút 2:10")
        async with self.sessions() as db:
            count = await db.scalar(select(func.count()).select_from(AnswerReport))
        self.assertEqual((count, second.id, second.reason, second.status, second.reviewed_by),
                         (1, first.id, "WRONG_CITATION", "OPEN", None))

    async def test_the_report_outlives_a_deleted_conversation(self):
        from app.reports.entities import AnswerReport
        from app.sessions.entities import AgentSession

        report = await self.report()
        async with self.sessions() as db:
            await db.delete(await db.get(AgentSession, self.prepared.session_id))
            await db.commit()
        async with self.sessions() as db:
            self.assertIsNotNone(await db.get(AnswerReport, report.id))

    async def test_only_an_ai_manager_lists_and_reviews_reports(self):
        from app.api.reports import ReportReview, list_answer_reports, review_answer_report
        from app.core.problem import ProblemDetailException

        report = await self.report()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await list_answer_reports(status=None, page=1, size=20, db=db, user=self.learner)
            self.assertEqual(raised.exception.status, 403)
            with self.assertRaises(ProblemDetailException):
                await review_answer_report(ReportReview(status="REVIEWED"), report_id=report.id, db=db, user=self.learner)
            listed = await list_answer_reports(status="OPEN", page=1, size=20, db=db, user=ADMIN)
            reviewed = await review_answer_report(ReportReview(status="REVIEWED"), report_id=report.id, db=db, user=ADMIN)
        self.assertEqual((listed["total"], listed["items"][0]["answer"]), (1, "Bạn thử xem range dừng ở đâu?"))
        self.assertEqual((reviewed["status"], reviewed["reviewedBy"]), ("REVIEWED", "admin-1"))

    async def test_reports_older_than_a_year_are_purged(self):
        from app.reports.entities import AnswerReport
        from app.reports.service import AnswerReportService

        report = await self.report()
        later = datetime.now(timezone.utc) + timedelta(days=366)
        async with self.sessions() as db:
            self.assertEqual(await AnswerReportService(db).purge_stale(at=later), 1)
        async with self.sessions() as db:
            self.assertIsNone(await db.get(AnswerReport, report.id))
