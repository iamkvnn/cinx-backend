import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import httpx
from pydantic_ai import ModelRetry
from pydantic_ai.messages import ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart

from app.capabilities.instructor import grading_assist as grading
from app.materials.extract import UnsupportedMaterial
from app.tools.http import ToolHttpError

GRADING = {"title": "Essay", "description": "Write", "criteria": [{"id": "c1", "title": "Depth", "maxPoints": 10}],
           "submissions": [{"id": "s1", "content": "my work", "attachments": [
               {"id": "a1", "fileName": "work.pdf"}, {"id": "a2", "fileName": "work.txt", "textReadable": True}]}]}


def context(lesson="l1", submission="s1"):
    return SimpleNamespace(deps=SimpleNamespace(context=SimpleNamespace(lessonId=lesson, submissionId=submission)))


def learning(*answers):
    return patch.object(grading, "call_learning", AsyncMock(side_effect=list(answers)))


class GradingToolsTest(unittest.IsolatedAsyncioTestCase):
    async def test_no_open_submission_is_asked_for(self):
        with self.assertRaises(ModelRetry):
            await grading.grading_get_submission(context(submission=None))

    async def test_reads_the_rubric_and_the_work_without_the_learner(self):
        with learning(GRADING):
            read = await grading.grading_get_submission(context())
        self.assertEqual(read["criteria"][0]["criterionId"], "c1")
        self.assertTrue(all(a["textReadable"] for a in read["submission"]["attachments"]))
        with learning({"error": "no"}):
            self.assertEqual(await grading.grading_get_submission(context()), {"error": "no"})
        with learning(GRADING):
            self.assertIn("error", await grading.grading_get_submission(context(submission="other")))

    async def test_reads_a_text_attachment(self):
        with learning(GRADING, {"content": "hello"}):
            read = await grading.grading_read_attachment(context(), "a2")
        self.assertFalse(read["truncated"])
        with learning(GRADING, {"error": "refused"}):
            self.assertEqual(await grading.grading_read_attachment(context(), "a2"), {"error": "refused"})
        with learning(GRADING):
            self.assertIn("error", await grading.grading_read_attachment(context(), "missing"))
        with learning({"error": "no"}):
            self.assertEqual(await grading.grading_read_attachment(context(), "a2"), {"error": "no"})

    async def test_reads_a_pdf_or_says_why_it_cannot(self):
        for outcome, key in ((("page one",), "content"), ((None,), "error")):
            with learning(GRADING), patch.object(grading, "submission_pdf_text", AsyncMock(return_value=outcome[0])):
                self.assertIn(key, await grading.grading_read_attachment(context(), "a1"))
        down = AsyncMock(side_effect=ToolHttpError(503, "UPSTREAM_UNAVAILABLE", "down", True))
        with learning(GRADING), patch.object(grading, "submission_pdf_text", down):
            self.assertIn("error", await grading.grading_read_attachment(context(), "a1"))

    async def test_a_suggestion_scores_every_criterion_once_within_its_points(self):
        score = grading.CriterionSuggestion(criterionId="c1", points=8, reason="clear")
        with learning(GRADING):
            made = await grading.grading_suggest(context(), [score], " Good. ", "note")
        self.assertEqual(made["suggestion"]["feedback"], "Good.")
        too_many = grading.CriterionSuggestion(criterionId="c1", points=11, reason="clear")
        for scores, feedback in (([], "x"), ([too_many], "x"), ([score], "  ")):
            with learning(GRADING), self.assertRaises(ModelRetry):
                await grading.grading_suggest(context(), scores, feedback)
        with learning({"error": "no"}):
            self.assertEqual(await grading.grading_suggest(context(), [score], "x"), {"error": "no"})
        with learning(GRADING):
            self.assertIn("error", await grading.grading_suggest(context(submission="other"), [score], "x"))

    def test_the_turn_ends_with_a_suggestion_unless_nothing_could_be_read(self):
        def turn(tool, content):
            return [ModelResponse(parts=[ToolCallPart(tool, {}, "c")]), ModelRequest(parts=[ToolReturnPart(tool, content, "c")])]

        self.assertIsNotNone(grading._suggestion_given(turn("grading_get_submission", {}), None))
        self.assertIsNone(grading._suggestion_given(turn("grading_get_submission", {"error": "x"}), None))
        self.assertIsNone(grading._suggestion_given(turn("grading_suggest", {}), None))


class SubmissionPdfTest(unittest.IsolatedAsyncioTestCase):
    async def read(self, handler):
        with patch.object(grading, "service_access_token", AsyncMock(return_value="t")):
            return await grading.submission_pdf_text("s1", "a1", "w.pdf", transport=httpx.MockTransport(handler))

    async def test_missing_refused_unreachable_and_unreadable(self):
        self.assertIsNone(await self.read(lambda request: httpx.Response(404)))
        with self.assertRaises(ToolHttpError):
            await self.read(lambda request: httpx.Response(503))

        def unreachable(request):
            raise httpx.ConnectError("down")

        with self.assertRaises(ToolHttpError):
            await self.read(unreachable)
        with patch.object(grading, "extract", side_effect=UnsupportedMaterial("scan")):
            self.assertIsNone(await self.read(lambda request: httpx.Response(200, content=b"%PDF")))
        unit = SimpleNamespace(locator="p1", text="hello")
        with patch.object(grading, "extract", return_value=[unit]):
            self.assertEqual(await self.read(lambda request: httpx.Response(200, content=b"%PDF")), "[p1] hello")
