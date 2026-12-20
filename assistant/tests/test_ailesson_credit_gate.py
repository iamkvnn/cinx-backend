"""Out of credit (spec ai-lesson-authoring, US-AIC-01 and US-AIC-07; BR-AIC-02): a new draft is refused before it is made,
and the drafts already written stay as they are."""

import unittest

import httpx
from sqlalchemy import select

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from app.billing.entities import CreditCounter
from app.core.problem import ProblemDetailException
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.service import LessonDraftService, produce_first_draft
from app.tools.http import ServiceClient
from tests.test_lesson_drafts import INSTRUCTOR, OUTLINE, FakeLearning, found, script, writer


class TwoLessonsLearning(FakeLearning):
    """The FakeLearning course with a second VIDEO lesson, so a second draft can be asked for."""

    def __call__(self, request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/v1/courses/c1/draft/curriculum":
            lessons = [{"id": "l1", "title": "Lỗi đánh chỉ mục", "lessonType": "VIDEO"},
                       {"id": "l2", "title": "Bài hai", "lessonType": "VIDEO"}]
            return httpx.Response(200, json={"success": True, "message": "",
                                             "data": {"sections": [{"title": "Chỉ mục", "lessons": lessons}]}})
        return super().__call__(request)


class CreditGateTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(TwoLessonsLearning()))
        self.editor = support.user("e1", INSTRUCTOR)

    async def create(self, lesson: str):
        async with self.sessions() as db:
            return await LessonDraftService(db, self.client).create(self.editor, "c1", lesson, None, "vi", 3, OUTLINE)

    async def spend_all(self):
        """Mark the owner's credit as fully used, as if the drafts so far had spent the whole allowance."""
        async with self.sessions() as db:
            [counter] = (await db.scalars(select(CreditCounter))).all()
            counter.used = 100
            await db.commit()

    # TC-AIC-01-02
    async def test_an_owner_with_no_credit_left_is_refused_and_no_draft_is_made(self):
        await support.grant_credits(self.sessions, "o1", limit=100)
        draft = await self.create("l1")
        model, _ = writer(script())
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "open")
        await self.spend_all()
        with self.assertRaises(ProblemDetailException) as spent:
            await self.create("l2")
        self.assertEqual((spent.exception.status, spent.exception.code), (429, "QUOTA_EXCEEDED"))
        self.assertRegex(spent.exception.detail, r"come back on \d{4}-\d{2}-\d{2}")
        async with self.sessions() as db:
            self.assertEqual((await db.scalars(select(LessonDraft).where(LessonDraft.lesson_id == "l2"))).all(), [])

    # TC-AIC-07-03
    async def test_drafts_already_written_stay_and_the_next_lesson_is_not_drafted_once_credit_runs_out(self):
        await support.grant_credits(self.sessions, "o1", limit=100)
        draft = await self.create("l1")
        model, _ = writer(script())
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "open")
        await self.spend_all()
        with self.assertRaises(ProblemDetailException) as spent:
            await self.create("l2")
        self.assertEqual(spent.exception.status, 429)
        async with self.sessions() as db:
            kept = await db.get(LessonDraft, draft.id)
            lessons = sorted(d.lesson_id for d in (await db.scalars(select(LessonDraft))).all())
        self.assertEqual((kept.status, kept.version, len(kept.scenes), lessons), ("OPEN", 2, 3, ["l1"]))


if __name__ == "__main__":
    unittest.main()
