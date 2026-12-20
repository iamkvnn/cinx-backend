import json
import unittest
from typing import get_args

import httpx

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from pydantic_ai.messages import ModelResponse, TextPart, UserPromptPart
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.usage import RequestUsage
from sqlalchemy import select

from app.agent.persona import Placement
from app.agent.registry import registry
from app.billing.entities import CreditCounter
from app.core.problem import ProblemDetailException
from app.knowledge.service import Passage as KnowledgePassage
from app.lesson_drafts.entities import LessonDraft, LessonDraftRevision
from app.lesson_drafts.schemas import DraftPatch, SceneKind, UpdateScene, estimate_seconds
from app.lesson_drafts.service import (LESSON_AUTHOR_CAPABILITY, AgentDraftAccess, LessonDraftService,
                                       produce_first_draft, unsourced, view)
from app.lesson_drafts.writer import Passage
from app.messaging.consumer import handle_lesson_deleted
from app.tools.http import ServiceClient


INSTRUCTOR = frozenset({"assistant.agent.use.instructor"})
NARRATION = "Chỉ mục ghép giống danh bạ xếp theo họ rồi mới tới tên, nên cột đứng đầu phải là cột bạn luôn lọc."


# the outline the instructor approved in the chat: kind, title and seconds per scene
OUTLINE = [{"kind": "title", "title": "Lỗi đánh chỉ mục", "seconds": 10},
           {"kind": "bullets", "title": "Thứ tự cột", "seconds": 20},
           {"kind": "takeaway", "title": "Ghi nhớ", "seconds": 10}]


def script(*, cite: str | None = "P1", narration: str = NARRATION) -> list[dict]:
    """What the model answers for the outline's three scenes: each scene's beats."""
    return [
        {"subtitle": "Chương 2", "intro": narration, "citations": []},
        {"points": [{"line": "Cột lọc đứng đầu", "say": narration}, {"line": "Danh bạ theo họ", "say": narration}],
         "citations": [{"ref": cite, "quote": "Quy tắc tiền tố trái nhất"}] if cite else []},
        {"points": [{"line": "Cột luôn lọc", "say": narration}], "citations": []},
    ]


def writer(answers: list[dict]) -> tuple[FunctionModel, list[str]]:
    """Answers each call with the next script and a fixed usage (1500 in, 500 out: 4 credits)."""
    prompts: list[str] = []

    async def respond(messages, info: AgentInfo) -> ModelResponse:
        prompts.append("".join(p.content for m in messages for p in m.parts if isinstance(p, UserPromptPart)))
        return ModelResponse(parts=[TextPart(json.dumps(answers.pop(0), ensure_ascii=False))],
                             usage=RequestUsage(input_tokens=1500, output_tokens=500))

    return FunctionModel(function=respond, model_name="lesson-writer"), prompts


class FakeLearning:
    """The editor check (c1 only, owned by o1) and the draft curriculum with one VIDEO and one QUIZ lesson."""

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path == "/api/v1/learning/instructor/courses/c1":
            return httpx.Response(200, json={"success": True, "message": "", "data": {"id": "c1", "ownerId": "o1"}})
        if path == "/api/v1/courses/c1/draft/curriculum":
            lessons = [{"id": "l1", "title": "Lỗi đánh chỉ mục", "lessonType": "VIDEO"},
                       {"id": "q1", "title": "Quiz", "lessonType": "QUIZ"}]
            return httpx.Response(200, json={"success": True, "message": "",
                                             "data": {"sections": [{"title": "Chỉ mục", "lessons": lessons}]}})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no"})


async def found(passages):
    async def search(query, course_id):
        return passages
    return search


class LessonDraftTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(FakeLearning()))
        self.editor = support.user("e1", INSTRUCTOR)
        await support.grant_credits(self.sessions, "o1", limit=100)

    async def create(self, lesson="l1", user=None) -> LessonDraft:
        async with self.sessions() as db:
            return await LessonDraftService(db, self.client).create(user or self.editor, "c1", lesson, None, "vi", 3, OUTLINE)

    async def opened(self, answers=None, passages=()) -> LessonDraft:
        draft = await self.create()
        model, _ = writer(answers or script())
        search = await found(list(passages))
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, search), "open")
        return await self.row(draft.id)

    async def row(self, draft_id: str) -> LessonDraft:
        async with self.sessions() as db:
            return await db.get(LessonDraft, draft_id)

    async def patch(self, draft_id, version, ops, user=None):
        async with self.sessions() as db:
            return await LessonDraftService(db, self.client).patch(
                user or self.editor, draft_id, DraftPatch.model_validate({"version": version, "ops": ops}))

    # TC-AIC-01-01
    async def test_the_first_draft_cites_only_passages_it_was_given_and_the_owner_pays(self):
        passage = KnowledgePassage("material:m1", "Giáo trình.pdf", None, "[p.118] Quy tắc tiền tố trái nhất…", 0.8)
        draft = await self.opened(passages=[passage])
        self.assertEqual((draft.status, draft.version, draft.owner_id, draft.created_by), ("OPEN", 2, "o1", "e1"))
        self.assertEqual(draft.brief, "Chỉ mục · Lỗi đánh chỉ mục")
        title, middle, _ = draft.scenes
        self.assertEqual(middle["sources"], [{"materialId": "m1", "file": "Giáo trình.pdf", "locator": "p.118",
                                              "quote": "Quy tắc tiền tố trái nhất"}])
        self.assertEqual((title["sources"], title["origin"]), ([], "ai"))
        # every scene is one of the scene library's kinds and carries its words
        self.assertTrue(all(s["kind"] in get_args(SceneKind) and s["narration"] for s in draft.scenes))
        # two points, each with its words: the narration is both, in screen order
        self.assertEqual(middle["seconds"], estimate_seconds(f"{NARRATION} {NARRATION}"))
        body = view(draft)
        self.assertEqual((body["unsourcedCount"], body["seconds"]), (2, 4 * estimate_seconds(NARRATION)))
        async with self.sessions() as db:
            [counter] = (await db.scalars(select(CreditCounter))).all()
        # one call per scene, 1500 in and 500 out each
        self.assertEqual((counter.user_id, counter.used, counter.reserved), ("o1", 11, 0))

    # TC-AIC-01-04
    async def test_a_course_without_material_marks_every_ai_scene_unsourced(self):
        draft = await self.opened(passages=[])
        self.assertEqual(len(draft.scenes), 3)
        self.assertTrue(all(unsourced(scene) for scene in draft.scenes))
        self.assertEqual(view(draft)["unsourcedCount"], 3)

    async def test_an_invented_ref_is_dropped_and_an_empty_narration_is_retried_once_then_not_charged(self):
        draft = await self.opened(answers=script(cite="P9"))
        self.assertEqual(draft.scenes[1]["sources"], [])
        async with self.sessions() as db:
            await db.delete(await db.get(LessonDraft, draft.id))
            await db.commit()
        draft = await self.create()
        model, prompts = writer(script(narration="") + script(narration=""))
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "failed")
        failed = await self.row(draft.id)
        self.assertEqual((failed.status, failed.error, failed.credits), ("FAILED", "VALIDATION_FAILED", 0))
        # the first scene and its one retry
        self.assertIn("The approved outline", prompts[0])
        self.assertIn("rejected", prompts[1])

    async def test_one_draft_per_lesson_and_only_video_or_article(self):
        await self.create()
        with self.assertRaises(ProblemDetailException) as again:
            await self.create()
        self.assertEqual(again.exception.status, 409)
        with self.assertRaises(ProblemDetailException) as quiz:
            await self.create(lesson="q1")
        self.assertEqual(quiz.exception.status, 400)

    async def test_a_course_the_caller_cannot_edit_is_not_found(self):
        draft = await self.opened()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as denied:
                await LessonDraftService(db, self.client).create(self.editor, "c2", "l1", None, "vi", 3, OUTLINE)
        self.assertEqual(denied.exception.status, 404)
        async with self.sessions() as db:
            draft.course_id = "c2"
            db.add(await db.merge(draft))
            await db.commit()
        with self.assertRaises(ProblemDetailException) as hidden:
            await self.patch(draft.id, 2, [{"op": "delete", "sceneId": "s1"}])
        self.assertEqual(hidden.exception.status, 404)

    async def test_edits_apply_in_order_keep_a_revision_and_a_stale_version_conflicts(self):
        draft = await self.opened()
        saved, touched = await self.patch(draft.id, 2, [
            {"op": "update", "sceneId": "s2", "narration": "Ngắn thôi."},
            {"op": "insert", "index": 1, "sceneId": "n1",
             "scene": {"kind": "code", "heading": "Ví dụ", "code": "SELECT 1;", "narration": "Xem câu lệnh."}},
            {"op": "move", "sceneId": "s3", "index": 0},
            {"op": "delete", "sceneId": "s1"},
        ])
        self.assertEqual([s["id"] for s in saved.scenes], ["s3", "n1", "s2"])
        self.assertEqual(touched, ["s2", "n1", "s3"])
        edited = saved.scenes[2]
        # an author's edit makes the scene theirs, so it no longer counts as unsourced
        self.assertEqual((edited["origin"], edited["seconds"]), ("instructor", estimate_seconds("Ngắn thôi.")))
        self.assertEqual(saved.version, 3)
        with self.assertRaises(ProblemDetailException) as stale:
            await self.patch(draft.id, 2, [{"op": "delete", "sceneId": "s2"}])
        self.assertEqual((stale.exception.status, stale.exception.code), (409, "CONFLICT"))
        async with self.sessions() as db:
            [revision] = (await db.scalars(select(LessonDraftRevision))).all()
        self.assertEqual((revision.version, revision.actor, len(revision.scenes)), (2, "instructor", 3))

    async def test_the_last_scene_and_a_bad_shape_are_refused_and_a_new_kind_is_redrawn(self):
        draft = await self.opened()
        await self.patch(draft.id, 2, [{"op": "delete", "sceneId": "s1"}, {"op": "delete", "sceneId": "s2"}])
        with self.assertRaises(ProblemDetailException) as last:
            await self.patch(draft.id, 3, [{"op": "delete", "sceneId": "s3"}])
        self.assertEqual(last.exception.status, 400)
        reshaped, _ = await self.patch(draft.id, 3, [{"op": "update", "sceneId": "s3", "kind": "compare"}])
        self.assertEqual(reshaped.scenes[0]["columns"], [{"title": "", "items": ["Cột luôn lọc"]},
                                                         {"title": "", "items": []}])
        with self.assertRaises(ProblemDetailException) as shape:
            await self.patch(draft.id, 4, [{"op": "move", "sceneId": "gone", "index": 0}])
        self.assertEqual(shape.exception.status, 400)

    async def test_the_agent_edits_keep_ai_origin_and_return_the_changed_scenes(self):
        draft = await self.opened()
        async with self.sessions() as db:
            access = AgentDraftAccess(db, self.client, self.editor)
            body, touched = await access.edit(draft.id, 2, [UpdateScene(op="update", sceneId="s1", heading="Mở đầu")])
            read = await access.read("c1", "l1")
        self.assertEqual((touched, body["changed"], body["scenes"][0]["origin"]), (["s1"], ["s1"], "ai"))
        self.assertEqual(read["scenes"][0]["heading"], "Mở đầu")

    async def test_a_deleted_lesson_drops_its_draft_once(self):
        draft = await self.opened()
        body = json.dumps({"lessonId": "l1", "courseId": "c1"}).encode()
        self.assertEqual(await handle_lesson_deleted(self.sessions, body, "ev1"), "dropped")
        self.assertEqual(await handle_lesson_deleted(self.sessions, body, "ev1"), "duplicate")
        self.assertIsNone(await self.row(draft.id))

    def test_the_capability_is_offered_in_the_lesson_workspace_and_the_course_editor(self):
        capability = registry.get(LESSON_AUTHOR_CAPABILITY)
        self.assertEqual(capability.placements, frozenset({Placement.INSTRUCTOR_LESSON_DRAFT.value, Placement.INSTRUCTOR_COURSE.value}))
        self.assertEqual(Placement.INSTRUCTOR_LESSON_DRAFT.persona.value, "instructor")

    def test_a_passage_locator_is_read_from_its_opening_bracket(self):
        self.assertEqual(Passage("P1", "m", "f", "[slide 4] Chỉ mục").locator, "slide 4")
        self.assertEqual(Passage("P1", "m", "f", "không có").locator, "")


if __name__ == "__main__":
    unittest.main()
