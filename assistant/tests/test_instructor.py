import json
import unittest
from datetime import datetime, timezone

import httpx

from tests import support


def client(handler):
    from app.tools.http import ServiceClient

    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "ok", "data": data})


DRAFT = {"title": "Spring", "description": "old", "category": {"id": "cat-1", "name": "Backend"}, "price": 499000,
         "discountedPrice": None, "isInSubscription": True, "duration": 600, "hasCertificate": False,
         "certificateTitle": None, "outcomes": []}


class CreditFeatureTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def test_learning_and_studio_turns_spend_one_pool(self):
        from app.billing.credits import CreditService
        from app.core.problem import ProblemDetailException

        # 100 credits: a learner hold of 60 leaves 40 for the Studio, then nothing
        await support.grant_credits(self.sessions, "u1", limit=100)
        async with self.sessions() as db:
            await CreditService(db).reserve("u1", "r1", 60)
        async with self.sessions() as db:
            self.assertEqual((await CreditService(db).reserve("u1", "r2", 60)).amount, 40)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await CreditService(db).reserve("u1", "r3", 60)
        # everything is held but nothing is spent yet: worth trying again
        self.assertEqual((raised.exception.code, raised.exception.retryable), ("CREDITS_RESERVED", True))
        for reservation, charge in (("r1", 60), ("r2", 40)):
            async with self.sessions() as db:
                await CreditService(db).settle(reservation, charge)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await CreditService(db).reserve("u1", "r3", 60)
        self.assertEqual(raised.exception.code, "QUOTA_EXCEEDED")


class CourseActionsTest(unittest.IsolatedAsyncioTestCase):
    async def test_summary_refuses_when_price_moved_since_the_proposal(self):
        from app.capabilities.instructor.course_author import CourseSummary, _update_summary
        from app.tools.http import ToolHttpError

        sent = []

        def handler(request):
            sent.append(request.method)
            return ok({**DRAFT, "price": 599000})

        payload = CourseSummary.model_validate({"courseId": "c1", "description": "new", "outcomes": ["x"],
                                                "base": {"title": "Spring", "categoryId": "cat-1", "price": 499000}})
        with self.assertRaises(ToolHttpError) as raised:
            await _update_summary(payload, "assistant-action:a1:v1", "t", client(handler))
        self.assertEqual((raised.exception.code, sent), ("DRAFT_CHANGED", ["GET"]))

    async def test_summary_puts_the_whole_draft_with_the_proposed_text(self):
        from app.capabilities.instructor.course_author import CourseSummary, _update_summary

        bodies = []

        def handler(request):
            if request.method == "GET":
                return ok(DRAFT)
            bodies.append(json.loads(request.content))
            return ok({"id": "c1"})

        payload = CourseSummary.model_validate({"courseId": "c1", "description": "new", "outcomes": ["Build APIs"],
                                                "base": {"title": "Spring", "categoryId": "cat-1", "price": 499000,
                                                         "isInSubscription": True, "duration": 600}})
        await _update_summary(payload, "assistant-action:a1:v1", "t", client(handler))
        self.assertEqual((bodies[0]["description"], bodies[0]["outcomes"], bodies[0]["categoryId"], bodies[0]["aiAssisted"]),
                         ("new", ["Build APIs"], "cat-1", True))

    async def test_summary_renames_the_course_only_while_its_name_is_unchanged(self):
        from app.capabilities.instructor.course_author import CourseSummary, _update_summary
        from app.tools.http import ToolHttpError

        bodies = []

        def handler(request):
            if request.method == "GET":
                return ok(DRAFT)
            bodies.append(json.loads(request.content))
            return ok({"id": "c1"})

        fields = {"courseId": "c1", "description": "new", "outcomes": ["x"], "newTitle": "Spring in practice"}
        base = {"title": DRAFT["title"], "categoryId": "cat-1", "price": 499000}
        result = await _update_summary(CourseSummary.model_validate({**fields, "base": base}),
                                       "assistant-action:a1:v1", "t", client(handler))
        self.assertEqual((bodies[0]["title"], "title" in result["updated"]), ("Spring in practice", True))
        with self.assertRaises(ToolHttpError):
            await _update_summary(CourseSummary.model_validate({**fields, "base": {**base, "title": "Old name"}}),
                                  "assistant-action:a1:v2", "t", client(handler))
        self.assertEqual(len(bodies), 1)

    async def test_outline_gives_every_create_its_own_key(self):
        from app.capabilities.instructor.course_author import CourseOutline, _add_outline

        keys = []
        flags = []

        def handler(request):
            keys.append((request.url.path.rsplit("/", 1)[-1], request.headers.get("Idempotency-Key")))
            flags.append(json.loads(request.content).get("aiAssisted"))
            return ok({"id": f"id-{len(keys)}"})

        payload = CourseOutline.model_validate({"courseId": "c1", "sections": [
            {"title": "A", "lessons": [{"title": "a1", "lessonType": "VIDEO"}, {"title": "a2", "lessonType": "QUIZ"}]}]})
        await _add_outline(payload, "assistant-action:a1:v2", "t", client(handler))
        self.assertEqual([k for _, k in keys], ["assistant-action:a1:v2:s0", "assistant-action:a1:v2:l0.0",
                                                "assistant-action:a1:v2:l0.1"])
        self.assertEqual(flags, [True, True, True])


class PracticeQuestionTest(unittest.TestCase):
    def test_single_choice_needs_exactly_one_correct_option(self):
        from pydantic import ValidationError

        from app.practice.service import PracticeQuestion

        options = [{"optionText": "a", "isCorrect": True}, {"optionText": "b", "isCorrect": True}]
        with self.assertRaises(ValidationError):
            PracticeQuestion(questionText="?", questionType="SINGLE_CHOICE", options=options, explanation="e")
        PracticeQuestion(questionText="?", questionType="MULTI_CHOICE", options=options, explanation="e")


class ExcerptsTest(unittest.IsolatedAsyncioTestCase):
    async def test_spread_evenly_over_the_course_only(self):
        from app.knowledge.service import KnowledgeService
        from app.practice.service import excerpts

        sessions = await support.memory_store(self)
        embedder = support.FakeEmbedder()
        async with sessions() as db:
            service = KnowledgeService(db, embedder)
            pieces = [f"[p.{i}] part {i}" for i in range(1, 11)]
            await service.write_embedded(document_id="material:m1", source_type="MATERIAL", title="Slides.pdf",
                                         source_url=None, namespace="c1", content_hash=None, pieces=pieces,
                                         vectors=await embedder.embed(pieces))
            await service.write_embedded(document_id="material:m2", source_type="MATERIAL", title="Other.pdf",
                                         source_url=None, namespace="c2", content_hash=None, pieces=["[p.1] x"],
                                         vectors=await embedder.embed(["[p.1] x"]))
            await db.commit()
        async with sessions() as db:
            picked = await excerpts(db, "c1", None, 5)
        # ten chunks, five wanted: every second one, starting at the first
        self.assertEqual([source for source, _ in picked],
                         ["Slides.pdf: p.1", "Slides.pdf: p.3", "Slides.pdf: p.5", "Slides.pdf: p.7", "Slides.pdf: p.9"])


class MaterialsTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def test_registering_needs_an_editor_of_the_course(self):
        from app.core.problem import ProblemDetailException
        from app.materials.service import MaterialService

        denied = client(lambda request: httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no"}))
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await MaterialService(db, denied).register(support.user("u1"), "c1", "courses/x-a.pdf", "a.pdf",
                                                           "application/pdf")
        self.assertEqual(raised.exception.status, 404)

    async def test_unreadable_file_fails_and_a_good_one_is_indexed_by_page(self):
        from app.materials.entities import CourseMaterial
        from app.materials.extract import Unit
        from app.materials.service import extract_pending

        stamp = datetime(2026, 10, 8, tzinfo=timezone.utc)
        async with self.sessions() as db:
            for material_id, key in (("m1", "courses/good.pdf"), ("m2", "courses/bad.pdf")):
                db.add(CourseMaterial(id=material_id, course_id="c1", uploaded_by="u1", file_key=key, file_name=f"{material_id}.pdf",
                                      content_type="application/pdf", status="PENDING", units=0, attempts=0,
                                      created_at=stamp, updated_at=stamp))
            await db.commit()

        async def fetch(key):
            return b"good" if "good" in key else b"bad"

        def fake_extract(content, content_type, name):
            from app.materials.extract import UnsupportedMaterial

            if content == b"bad":
                raise UnsupportedMaterial("The file could not be read")
            return [Unit("p.1", "Spring Boot là gì"), Unit("p.2", "Bean và DI")]

        from unittest import mock

        with mock.patch("app.materials.service.extract", fake_extract):
            await extract_pending(self.sessions, support.FakeEmbedder(), fetch)
        async with self.sessions() as db:
            good, bad = await db.get(CourseMaterial, "m1"), await db.get(CourseMaterial, "m2")
        self.assertEqual((good.status, good.units), ("READY", 2))
        self.assertEqual(bad.status, "FAILED")


GRADING = {"lessonId": "l1", "courseId": "c1", "title": "Essay", "description": "Write 500 words",
           "criteria": [{"id": "k1", "title": "Argument", "maxPoints": 6}, {"id": "k2", "title": "Style", "maxPoints": 4}],
           "submissions": [{"id": "s1", "userId": "u9", "learnerName": "Lan", "learnerAvatarUrl": "https://a/x.png",
                            "content": "My essay", "attachments": []}]}


class GradingAssistTest(unittest.IsolatedAsyncioTestCase):
    def ctx(self, submission_id="s1"):
        from types import SimpleNamespace

        from app.agent.deps import PageContext

        deps = SimpleNamespace(user=support.user("i1"), client=client(lambda request: ok(GRADING)),
                               context=PageContext(lessonId="l1", submissionId=submission_id))
        return SimpleNamespace(deps=deps)

    async def test_submission_read_leaves_out_the_learner_identity(self):
        from app.capabilities.instructor.grading_assist import grading_get_submission

        result = await grading_get_submission(self.ctx())
        flat = json.dumps(result)
        self.assertNotIn("Lan", flat)
        self.assertNotIn("u9", flat)
        self.assertEqual([c["maxPoints"] for c in result["criteria"]], [6, 4])

    async def test_points_above_the_criterion_maximum_are_sent_back(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.grading_assist import CriterionSuggestion, grading_suggest

        scores = [CriterionSuggestion(criterionId="k1", points=6.5, reason="a"),
                  CriterionSuggestion(criterionId="k2", points=4, reason="b")]
        with self.assertRaises(ModelRetry):
            await grading_suggest(self.ctx(), scores, "Good")

    async def test_every_criterion_is_scored_exactly_once(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.grading_assist import CriterionSuggestion, grading_suggest

        for scores in ([CriterionSuggestion(criterionId="k1", points=3, reason="a")],
                       [CriterionSuggestion(criterionId="k1", points=3, reason="a"),
                        CriterionSuggestion(criterionId="k1", points=2, reason="b")]):
            with self.assertRaises(ModelRetry):
                await grading_suggest(self.ctx(), scores, "Good")

    async def test_a_valid_suggestion_is_returned_at_the_maximum_boundary(self):
        from app.capabilities.instructor.grading_assist import CriterionSuggestion, grading_suggest

        # 6 == maxPoints of k1 and 0 is the floor of k2: both allowed
        scores = [CriterionSuggestion(criterionId="k1", points=6, reason="clear thesis"),
                  CriterionSuggestion(criterionId="k2", points=0, reason="no structure")]
        result = await grading_suggest(self.ctx(), scores, "  Work on structure.  ")
        self.assertEqual((result["status"], result["suggestion"]["submissionId"], result["suggestion"]["feedback"]),
                         ("GRADING_SUGGESTION", "s1", "Work on structure."))

    async def test_a_submission_outside_the_assignment_is_refused(self):
        from app.capabilities.instructor.grading_assist import grading_get_submission

        result = await grading_get_submission(self.ctx(submission_id="other"))
        self.assertIn("error", result)

    def test_turn_may_end_without_a_suggestion_when_the_submission_could_not_be_read(self):
        from pydantic_ai.messages import ModelRequest, ToolReturnPart

        from app.capabilities.instructor.grading_assist import _suggestion_given

        failed = [ModelRequest(parts=[ToolReturnPart("grading_get_submission", {"error": "not in this assignment"}, "c1")])]
        read = [ModelRequest(parts=[ToolReturnPart("grading_get_submission", {"criteria": []}, "c1")])]
        self.assertIsNone(_suggestion_given(failed, None))
        self.assertIsNotNone(_suggestion_given(read, None))

    def test_grading_assist_is_off_until_legal_signs_it_off(self):
        from app.agent.registry import LegalClass, registry

        capability = registry.get("instructor.grading_assist")
        self.assertEqual((capability.enabled_by_default, capability.legal_class, capability.permissions),
                         (False, LegalClass.HIGH_RISK_CANDIDATE, frozenset({"learning.submission.grade.own"})))


if __name__ == "__main__":
    unittest.main()
