import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from pydantic_ai import ModelRetry

from app.capabilities.instructor import course_author as author

DRAFT = {"title": "Python basics", "category": {"id": "c"}, "price": 10, "publishStatus": "DRAFT", "outcomes": ["a"]}


def context():
    deps = SimpleNamespace(propose=AsyncMock(return_value={"status": "PENDING_APPROVAL"}), material_refs={("m1", "p1"): "notes.pdf"})
    return SimpleNamespace(deps=deps)


class CourseProposalTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.draft = dict(DRAFT)
        self.curriculum = {"sections": [{"lessons": [{"title": "Variables"}]}]}
        for name, value in (("course_on_screen", lambda ctx: "course-1"),
                            ("editor_course", AsyncMock(side_effect=lambda *a: self.draft)),
                            ("learning_get_draft_curriculum", AsyncMock(side_effect=lambda *a: self.curriculum))):
            patcher = patch.object(author, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)

    async def test_a_summary_goes_on_a_card_with_its_base(self):
        ctx = context()
        await author.course_propose_summary(ctx, "About", ["Learn"], [], new_title="Python, the basics")
        kind, payload = ctx.deps.propose.await_args.args
        self.assertEqual((kind, payload["newTitle"]), ("course.update_summary", "Python, the basics"))

    async def test_summary_limits(self):
        for outcomes, title in ((["x"], "abc"), (["x"] * 6, ""), (["x" * 121], ""), ([], ""), ([], "A new name")):
            with self.assertRaises(ModelRetry):
                await author.course_propose_summary(context(), "About", outcomes, [], new_title=title)
        self.draft["publishStatus"] = "WAITING_APPROVAL"
        self.assertIn("error", await author.course_propose_summary(context(), "About", ["x"], []))

    async def test_an_outline_only_adds_new_lessons(self):
        ctx = context()
        section = author.OutlineSection(title="S", lessons=[{"title": "Loops", "type": "VIDEO"}])
        await author.course_propose_outline(ctx, [section], [author.Source(materialId="m1", file="f", locator="p1")])
        self.assertEqual(ctx.deps.propose.await_args.args[1]["sources"][0]["file"], "notes.pdf")
        again = author.OutlineSection(title="S", lessons=[{"title": "  VARIABLES ", "type": "VIDEO"}])
        with self.assertRaises(ModelRetry):
            await author.course_propose_outline(context(), [again], [])
        self.curriculum = {"error": "no access"}
        self.assertEqual(await author.course_propose_outline(context(), [section], []), {"error": "no access"})

    async def test_sources_must_come_from_this_turn(self):
        section = author.OutlineSection(title="S", lessons=[{"title": "Loops", "type": "VIDEO"}])
        unknown = author.Source(materialId="m2", file="f", locator="p9")
        for sources, extra in (([unknown], {}), ([], {"materials_only": True}), ([], {"ai_contribution": "x" * 301})):
            with self.assertRaises(ModelRetry):
                await author.course_propose_outline(context(), [section], sources, **extra)
