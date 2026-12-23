"""Layered layouts and illustrations (spec ai-lesson-styles, UC-AIS-07, 09, BR-AIS-18, 29..31): the page slot a scene
takes, the lesson's own layout set and a scene's page, label and illustration on the draft, the illustration writer and
its check, the job that draws them, and the tools that design them at lesson and scene level. Batch drafting is gone."""

import copy
import json
import unittest
import unittest.mock
from unittest.mock import patch

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

import httpx
from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from pydantic import ValidationError
from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel
from pydantic_ai.usage import RequestUsage
from sqlalchemy import select

from app.api import lesson_drafts as drafts_api
from app.billing.entities import CreditCounter
from app.core.database import Base as Tables, get_db
from app.core.problem import ProblemDetailException, problem_detail_exception_handler, validation_exception_handler
from app.lesson_drafts.contract import contract_dir, load_json
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.illustrations import allowed_for, check_illustration, draw, draw_prompt
from app.lesson_drafts.layout_writer import design_page, page_prompt
from app.lesson_drafts.layouts import family_a_hints, hints_of
from app.lesson_drafts.schemas import DraftPatch, UpdateScene
from app.lesson_drafts.service import LessonDraftService, apply_ops, produce_first_draft, view
from app.lesson_drafts.writer import Passage, scene_prompt, to_scene, write_scene
from app.main import app as main_app
from app.security.auth import current_user
from tests.test_lesson_drafts import INSTRUCTOR, NARRATION, LessonDraftTest, found
from tests.test_lesson_layouts import (CHECK_URL, DEFAULT, STYLE_URL, StyleToolsBase, at, reference, region_of,
                                       scripted, variant_of)


def flow() -> dict:
    """The contract's example illustration: a three-step flow."""
    return load_json("examples/illustration-flow.json")


def as_answer(stored: dict) -> dict:
    """A stored illustration as the model writes it: one flat object per node."""
    return {**stored, "nodes": [{"shape": shape, **attrs} for shape, attrs in stored["nodes"]]}


def node(shape: str, **attrs) -> list:
    return [shape, attrs]


def bullets_part(**design) -> dict:
    return {"points": [{"line": "Cột lọc đứng đầu", "say": NARRATION}, {"line": "Danh bạ theo họ", "say": NARRATION}],
            "citations": [], **design}


class IllustrationCheckTest(unittest.TestCase):
    def problems(self, *nodes, **fields) -> list[str]:
        return check_illustration({"nodes": list(nodes), **fields})

    def test_the_contracts_example_passes(self):
        self.assertEqual(check_illustration(flow()), [])

    # TC-AIS-11-04
    def test_the_node_limit_is_the_metrics(self):
        many = [node("circle", cx=50, cy=50, r=2, fill="brand")] * 80
        self.assertEqual(check_illustration({"nodes": many}), [])
        self.assertTrue(any("81 nodes; at most 80" in p for p in check_illustration({"nodes": many + [many[0]]})))
        self.assertTrue(check_illustration({"nodes": []}))
        self.assertEqual(allowed_for(2), 0)
        self.assertEqual((allowed_for(3), allowed_for(8), allowed_for(40)), (1, 2, 13))
        # a lesson of ten scenes has at most three illustrations
        self.assertEqual(allowed_for(10), 3)

    def test_only_shapes_and_palette_roles_and_never_text_or_markup(self):
        self.assertTrue(any("not a shape" in p for p in self.problems(node("text", x=1, y=2, fill="ink"))))
        self.assertTrue(any("not a shape" in p for p in self.problems(node("image", x=1, y=2, width=3, height=4))))
        self.assertTrue(any("colour role" in p for p in self.problems(node("circle", cx=5, cy=5, r=2, fill="#ff0000"))))
        self.assertTrue(any("not an attribute" in p for p in self.problems(node("circle", cx=5, cy=5, r=2, fill="brand", onclick="x"))))
        self.assertTrue(any("must be plain path" in p for p in self.problems(node("path", d="M0 0 <script>", fill="brand"))))
        self.assertTrue(self.problems(node("circle", cx=5, cy=5, r=2, fill="brand"), foo=1))

    def test_each_shape_needs_its_geometry_and_must_be_seen_and_inside_the_box(self):
        self.assertTrue(any("needs r" in p for p in self.problems(node("circle", cx=5, cy=5, fill="brand"))))
        self.assertTrue(any("fill or a stroke" in p for p in self.problems(node("circle", cx=5, cy=5, r=2))))
        self.assertTrue(any("fill or a stroke" in p for p in self.problems(node("rect", x=1, y=1, width=5, height=5, fill="none"))))
        self.assertTrue(any("outside the 0-100 box" in p for p in self.problems(node("circle", cx=95, cy=50, r=20, fill="brand"))))
        self.assertTrue(any("outside the 0-100 box" in p for p in self.problems(node("polygon", points="0,0 150,0 50,90", fill="soft"))))
        self.assertTrue(any("0.25 to 6" in p for p in self.problems(node("line", x1=1, y1=1, x2=9, y2=9, stroke="ink", strokeWidth=20))))
        self.assertTrue(any("cannot be negative" in p for p in self.problems(node("circle", cx=5, cy=5, r=-1, fill="brand"))))
        self.assertEqual(self.problems(node("line", x1=1, y1=1, x2=9, y2=9, stroke="ink", strokeWidth=2, round=True),
                                       idea="a line", aspect=1.5), [])
        self.assertTrue(self.problems(node("line", x1=1, y1=1, x2=9, y2=9, stroke="ink"), aspect=9))
        self.assertTrue(check_illustration("nope"))


class DrawTest(unittest.IsolatedAsyncioTestCase):
    SCENE = {"kind": "bullets", "heading": "Ba bước lọc", "lines": ["Lọc", "Sắp xếp", "Lấy kết quả"]}

    def drawing(self, **fields) -> dict:
        return {"idea": "ba bước", "aspect": 2.4, "nodes": [
            {"shape": "rect", "x": 4, "y": 30, "width": 26, "height": 40, "rx": 6, "fill": "soft", "stroke": "brand",
             "strokeWidth": 1.5},
            {"shape": "line", "x1": 32, "y1": 50, "x2": 40, "y2": 50, "stroke": "muted", "strokeWidth": 2, "round": True}],
            **fields}

    async def test_a_drawing_that_passes_is_stored_as_node_data_and_charged_to_the_given_usage(self):
        async def respond(messages, info):
            return ModelResponse(parts=[TextPart(json.dumps(self.drawing()))],
                                 usage=RequestUsage(input_tokens=1000, output_tokens=300))

        usage = RunUsage()
        drawn, problems = await draw("ba bước", self.SCENE, FunctionModel(function=respond), usage)
        self.assertEqual(problems, [])
        self.assertEqual(drawn["nodes"][0][0], "rect")
        self.assertEqual(drawn["nodes"][0][1], {"x": 4, "y": 30, "width": 26, "height": 40, "rx": 6, "fill": "soft",
                                                "stroke": "brand", "strokeWidth": 1.5})
        self.assertEqual((drawn["idea"], drawn["aspect"], check_illustration(drawn)), ("ba bước", 2.4, []))
        self.assertEqual((usage.requests, usage.input_tokens, usage.output_tokens), (1, 1000, 300))

    async def test_a_bad_drawing_is_sent_back_once_with_its_problems_then_dropped(self):
        bad = self.drawing()
        bad["nodes"][0]["fill"] = "ink"
        bad["nodes"][1]["x2"] = 400
        model, prompts = scripted([bad, bad])
        drawn, problems = await draw("ba bước", self.SCENE, model, RunUsage())
        self.assertIsNone(drawn)
        self.assertEqual(len(prompts), 2)
        self.assertIn("rejected", prompts[1])
        self.assertIn("outside the 0-100 box", prompts[1])
        self.assertTrue(problems)
        model, prompts = scripted([bad, self.drawing()])
        drawn, _ = await draw("ba bước", self.SCENE, model, RunUsage())
        self.assertIsNotNone(drawn)

    async def test_a_reply_that_is_not_a_drawing_is_sent_back_too(self):
        model, prompts = scripted(["not json", self.drawing()])
        drawn, _ = await draw("ba bước", self.SCENE, model, RunUsage())
        self.assertIsNotNone(drawn)
        self.assertIn("did not fit the shape of a drawing", prompts[1])

    def test_the_prompt_carries_the_guides_illustration_rules_an_example_and_the_limits(self):
        prompt = draw_prompt("ba bước", self.SCENE)
        for expected in ("ILLUSTRATION RULES", "Draw one only when the content has a shape", "three-step flow",
                         "at most 80 nodes", "Ba bước lọc", "ba bước"):
            self.assertIn(expected, prompt)


class SceneWriterTest(unittest.IsolatedAsyncioTestCase):
    OUTLINE = [{"id": "s1", "kind": "bullets", "heading": "Thứ tự cột", "seconds": 30}]
    OPTIONS = hints_of({"variants": {"bullets": [
        {"id": "x-1", "name": "Lưới", "useWhen": "four short points", "regions": []},
        {"id": "x-2", "name": "Hình", "useWhen": "points a diagram explains", "regions": [{"role": "illustration"}]},
        {"id": "x-3", "name": "Ba thẻ", "useWhen": "exactly three points", "regions": []}]}})["bullets"]

    async def write(self, part, left=1, options=None):
        model, prompts = scripted([part])
        result = await write_scene("brief", "vi", "VIDEO", self.OUTLINE, 0, "", [], model, RunUsage(), 30,
                                   self.OPTIONS if options is None else options, left)
        return result, prompts[0]

    async def test_the_prompt_lists_the_applicable_variants_with_their_use_when(self):
        _, prompt = await self.write(bullets_part())
        for expected in ("1. Lưới — use when: four short points", "2. Hình — use when: points a diagram explains",
                         "[has an illustration region: take it only when you also set `illustrate`]",
                         "3. Ba thẻ", "still be drawn for 1 scene"):
            self.assertIn(expected, prompt)
        _, prompt = await self.write(bullets_part(), left=0)
        self.assertIn("No more illustrations are allowed", prompt)
        # without options the family A variants are offered
        _, prompt = await self.write(bullets_part(), options=[])
        first = family_a_hints()["bullets"][0]
        self.assertIn(f"1. {first['name']} — use when: {first['useWhen']}", prompt)

    async def test_the_scene_takes_the_slot_the_model_picked_and_its_label(self):
        (scene, problems, idea), _ = await self.write(bullets_part(slot=3, label="Bước 1", illustrate=None))
        self.assertEqual((problems, scene.layout, scene.layoutBy, scene.label, idea), ([], "slot-3", "ai", "Bước 1", None))

    async def test_no_slot_or_one_out_of_range_falls_back_to_slot_1_and_a_long_label_is_dropped(self):
        for slot in (None, 0, 4, 9):
            with self.subTest(slot=slot):
                (scene, _, _), _ = await self.write(bullets_part(slot=slot, label="một nhãn dài hơn hai mươi bốn ký tự"))
                self.assertEqual((scene.layout, scene.label), ("slot-1", None))

    async def test_the_illustration_idea_counts_only_while_the_lessons_allowance_lasts(self):
        (_, _, idea), _ = await self.write(bullets_part(illustrate="các bước lọc"), left=1)
        self.assertEqual(idea, "các bước lọc")
        (_, _, idea), _ = await self.write(bullets_part(illustrate="các bước lọc"), left=0)
        self.assertIsNone(idea)
        (_, _, idea), _ = await self.write(bullets_part(illustrate="null"), left=1)
        self.assertIsNone(idea)

    def test_a_slot_picked_for_a_kind_with_fewer_variants_wraps_to_slot_1(self):
        scene, _, _ = to_scene(0, "title", "Tiêu đề", {"subtitle": "Dòng", "intro": NARRATION, "slot": 3}, [], "s1")
        self.assertEqual(scene.layout, "slot-1")
        scene, _, _ = to_scene(0, "title", "Tiêu đề", {"subtitle": "Dòng", "intro": NARRATION, "slot": 2}, [], "s1")
        self.assertEqual(scene.layout, "slot-2")


OUTLINE6 = [{"kind": "title", "title": "Lỗi đánh chỉ mục", "seconds": 10},
            {"kind": "bullets", "title": "Thứ tự cột", "seconds": 20},
            {"kind": "bullets", "title": "Khi nào đánh chỉ mục", "seconds": 20},
            {"kind": "bullets", "title": "Chi phí của chỉ mục", "seconds": 20},
            {"kind": "bullets", "title": "Cách kiểm tra", "seconds": 20},
            {"kind": "takeaway", "title": "Ghi nhớ", "seconds": 10}]
GOOD = {"idea": "ba bước", "nodes": [{"shape": "circle", "cx": 50, "cy": 50, "r": 20, "fill": "brand"}]}
BAD = {"idea": "hỏng", "nodes": [{"shape": "circle", "cx": 50, "cy": 50, "r": 20, "fill": "ink"},
                                  {"shape": "circle", "cx": 500, "cy": 50, "r": 20, "fill": "ink"}]}


def router(slots: dict[str, int | None], marks: set[str], drawings: list[dict]) -> tuple[FunctionModel, list[str]]:
    """A model that answers a scene by its heading (a slot and, for the marked, an illustration idea) and a drawing from
    `drawings` in turn; every call costs 1500 in and 500 out."""
    prompts: list[str] = []

    async def respond(messages, info):
        prompt = "".join(p.content for m in messages for p in m.parts if hasattr(p, "content") and isinstance(p.content, str))
        prompts.append(prompt)
        if "ILLUSTRATION RULES" in prompt:
            body = drawings.pop(0)
        else:
            line = next(l for l in prompt.splitlines() if l.startswith(">> "))
            heading = next(h for h in slots if h in line)
            kind = prompt.split("Write scene", 1)[1].split("kind ", 1)[1].split(",", 1)[0]
            design = {"slot": slots[heading], **({"illustrate": "các bước"} if heading in marks else {})}
            body = ({"subtitle": "Chương", "intro": NARRATION, "citations": [], **design} if kind == "title" else
                    bullets_part(**design))
        return ModelResponse(parts=[TextPart(json.dumps(body, ensure_ascii=False))],
                             usage=RequestUsage(input_tokens=1500, output_tokens=500))

    return FunctionModel(function=respond, model_name="lesson-writer"), prompts


class JobTest(LessonDraftTest):
    async def drafted(self, slots, marks, drawings, hints=None, layout_set=None):
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(
                self.editor, "c1", "l1", None, "vi", 3, OUTLINE6, hints)
            if layout_set:
                (await db.get(LessonDraft, draft.id)).layout_set = layout_set
                await db.commit()
        model, prompts = router(slots, marks, drawings)
        outcome = await produce_first_draft(self.sessions, draft.id, lambda: model, await found([]))
        return outcome, await self.row(draft.id), prompts

    SLOTS = {"Lỗi đánh chỉ mục": None, "Thứ tự cột": 2, "Khi nào đánh chỉ mục": 1, "Chi phí của chỉ mục": 2,
             "Cách kiểm tra": 9, "Ghi nhớ": 2}

    async def test_each_scene_takes_a_slot_and_a_marked_scene_gets_a_drawing_up_to_one_in_three(self):
        marks = {"Thứ tự cột", "Chi phí của chỉ mục", "Cách kiểm tra"}
        outcome, draft, prompts = await self.drafted(self.SLOTS, marks, [GOOD, GOOD])
        self.assertEqual((outcome, draft.status), ("open", "OPEN"))
        by_heading = {s["heading"]: s for s in draft.scenes}
        # the model's picks, slot-1 when none or out of range
        self.assertEqual([s["layout"] for s in draft.scenes],
                         ["slot-1", "slot-2", "slot-1", "slot-2", "slot-1", "slot-2"])
        self.assertTrue(all(s["layoutBy"] == "ai" for s in draft.scenes))
        # six scenes allow two drawings: the earliest two marked, the third was told none were left
        self.assertEqual([bool(s["illustration"]) for s in draft.scenes], [False, True, False, True, False, False])
        self.assertEqual(check_illustration(by_heading["Thứ tự cột"]["illustration"]), [])
        self.assertIn("still be drawn for 2 scene", prompts[1])
        scene_prompts = [p for p in prompts if "ILLUSTRATION RULES" not in p]
        self.assertIn("No more illustrations are allowed", scene_prompts[4])
        # six scene calls and two drawings, each 1500 in and 500 out, all charged to the job
        async with self.sessions() as db:
            [counter] = (await db.scalars(select(CreditCounter))).all()
        self.assertEqual(counter.used, 28)

    async def test_a_drawing_that_fails_the_check_is_dropped_without_failing_the_draft_and_the_allowance_stays(self):
        marks = {"Thứ tự cột", "Khi nào đánh chỉ mục"}
        outcome, draft, _ = await self.drafted(self.SLOTS, marks, [BAD, BAD, GOOD])
        self.assertEqual((outcome, draft.status, draft.error), ("open", "OPEN", None))
        # the first marked scene's drawing was refused twice; the next marked one still took the allowance
        self.assertEqual([bool(s["illustration"]) for s in draft.scenes], [False, False, True, False, False, False])

    async def test_the_variants_come_from_the_course_hints_and_the_page_follows_the_picture(self):
        hints = hints_of({"variants": {"bullets": [
            {"id": "x-1", "name": "Lưới", "useWhen": "four short points", "regions": []},
            {"id": "x-2", "name": "Hình", "useWhen": "points a diagram explains", "regions": [{"role": "illustration"}]}]}})
        slots = {**self.SLOTS, "Thứ tự cột": 2, "Khi nào đánh chỉ mục": 2, "Chi phí của chỉ mục": 1, "Cách kiểm tra": 1}
        outcome, draft, prompts = await self.drafted(slots, {"Chi phí của chỉ mục"}, [GOOD, GOOD], hints=hints)
        self.assertEqual(outcome, "open")
        self.assertIn("1. Lưới — use when: four short points", prompts[1])
        self.assertIn(f"1. {family_a_hints()['title'][0]['name']} — use when:", prompts[0])
        layouts = {s["heading"]: (s["layout"], bool(s["illustration"])) for s in draft.scenes}
        # picked the diagram variant without an illustration: moved to the plain one; marked with a plain slot: moved to the diagram one
        self.assertEqual(layouts["Thứ tự cột"], ("slot-1", False))
        self.assertEqual(layouts["Khi nào đánh chỉ mục"], ("slot-1", False))
        self.assertEqual(layouts["Chi phí của chỉ mục"], ("slot-2", True))

    async def test_the_lessons_own_set_wins_over_the_courses_hints(self):
        lesson_set = {"id": "l1", "name": "Bài", "variants": {"bullets": [
            {"id": "l-1", "name": "Thẻ bài", "useWhen": "points of this lesson", "regions": []}]}}
        course = hints_of({"variants": {"bullets": [{"id": "c-1", "name": "Thẻ khoá", "useWhen": "course", "regions": []}]}})
        _, _, prompts = await self.drafted(self.SLOTS, set(), [], hints=course, layout_set=lesson_set)
        self.assertIn("1. Thẻ bài — use when: points of this lesson", prompts[1])
        self.assertNotIn("Thẻ khoá", prompts[1])

    async def test_a_lesson_of_two_scenes_has_no_illustration_allowance(self):
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", None, "vi", 3, OUTLINE6[:2])
        model, prompts = router(self.SLOTS, {"Thứ tự cột"}, [GOOD])
        await produce_first_draft(self.sessions, draft.id, lambda: model, await found([]))
        self.assertTrue(all("No more illustrations are allowed" in p for p in prompts))

    async def test_a_draft_needs_an_approved_outline_and_one_without_scenes_fails(self):
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", None, "vi", 3, [])
        self.assertEqual(raised.exception.status, 400)
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", None, "vi", 3, OUTLINE6[:1])
            (await db.get(LessonDraft, draft.id)).scenes = []
            await db.commit()
        model, prompts = router({}, set(), [])
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "failed")
        self.assertEqual((prompts, (await self.row(draft.id)).error), ([], "VALIDATION_FAILED"))


class DraftLayersTest(LessonDraftTest):
    """The lesson's own set, a scene's page, label and illustration live on the draft and move with its patches."""

    def page(self) -> dict:
        return {k: v for k, v in variant_of(reference("cards"), "bullets", 0).items() if k != "id"} | {"id": "pg-1"}

    async def test_a_new_draft_has_no_set_and_the_view_shows_it(self):
        draft = await self.opened()
        self.assertIsNone(draft.layout_set)
        body = view(draft)
        self.assertIn("layoutSet", body)
        self.assertIsNone(body["layoutSet"])
        self.assertEqual({k: body["scenes"][1][k] for k in ("page", "illustration", "label")},
                         {"page": None, "illustration": None, "label": None})

    async def test_a_patch_sets_replaces_and_removes_the_lesson_set_and_absent_leaves_it(self):
        draft = await self.opened()
        cards = reference("cards")
        async with self.sessions() as db:
            service = LessonDraftService(db, self.client)
            saved, touched = await service.patch(self.editor, draft.id, DraftPatch.model_validate(
                {"version": draft.version, "layoutSet": cards}))
        self.assertEqual((saved.version, touched, saved.layout_set["name"], saved.layout_set["grid"]),
                         (draft.version + 1, [], "Thẻ mềm", {"cols": 24, "rows": 12}))
        self.assertEqual(len(saved.scenes), 3)
        async with self.sessions() as db:
            kept, _ = await LessonDraftService(db, self.client).patch(
                self.editor, draft.id, DraftPatch.model_validate({"version": saved.version, "voice": "vi-1"}))
        self.assertEqual((kept.layout_set["id"], kept.voice), ("cards", "vi-1"))
        async with self.sessions() as db:
            cleared, _ = await LessonDraftService(db, self.client).patch(
                self.editor, draft.id, DraftPatch.model_validate({"version": kept.version, "layoutSet": None}))
        self.assertIsNone(cleared.layout_set)
        self.assertIsNone(view(cleared)["layoutSet"])

    async def test_a_lesson_set_that_fails_the_check_is_a_400_and_a_stale_version_a_409(self):
        draft = await self.opened()
        broken = copy.deepcopy(reference("cards"))
        region_of(variant_of(broken, "bullets"), "lines")["at"]["row"] = 1
        for body, status in (({"version": draft.version, "layoutSet": broken}, 400),
                             ({"version": draft.version, "layoutSet": {"id": "x"}}, 400),
                             ({"version": draft.version + 5, "layoutSet": reference("cards")}, 409)):
            with self.subTest(status=status):
                async with self.sessions() as db:
                    with self.assertRaises(ProblemDetailException) as raised:
                        await LessonDraftService(db, self.client).patch(self.editor, draft.id, DraftPatch.model_validate(body))
                self.assertEqual(raised.exception.status, status)
        self.assertIsNone((await self.row(draft.id)).layout_set)

    async def test_a_scenes_page_label_and_illustration_are_set_by_an_update_and_null_removes_them(self):
        draft = await self.opened()
        saved, touched = await self.patch(draft.id, draft.version, [
            {"op": "update", "sceneId": "s2", "page": self.page(), "label": "Bước 1", "illustration": flow()}])
        scene = saved.scenes[1]
        self.assertEqual((touched, scene["page"]["id"], scene["label"], scene["illustration"]["idea"]),
                         (["s2"], "pg-1", "Bước 1", flow()["idea"]))
        # another update leaves them
        again, _ = await self.patch(draft.id, saved.version, [{"op": "update", "sceneId": "s2", "heading": "Mới"}])
        self.assertEqual((again.scenes[1]["page"]["id"], again.scenes[1]["label"]), ("pg-1", "Bước 1"))
        cleared, _ = await self.patch(draft.id, again.version, [
            {"op": "update", "sceneId": "s2", "page": None, "label": None, "illustration": None}])
        self.assertEqual({k: cleared.scenes[1][k] for k in ("page", "label", "illustration")},
                         {"page": None, "label": None, "illustration": None})

    async def test_a_page_or_a_drawing_that_fails_its_check_or_a_long_label_is_refused(self):
        draft = await self.opened()
        broken_page = self.page()
        region_of(broken_page, "lines")["at"]["row"] = 1
        bad_drawing = {"nodes": [["circle", {"cx": 5, "cy": 5, "r": 2, "fill": "#f00"}]]}
        for fields in ({"page": broken_page}, {"illustration": bad_drawing}, {"label": "x" * 25}, {"layout": "slot-7"}):
            with self.subTest(fields=list(fields)):
                with self.assertRaises((ProblemDetailException, ValidationError)) as raised:
                    await self.patch(draft.id, draft.version, [{"op": "update", "sceneId": "s2", **fields}])
                self.assertEqual(getattr(raised.exception, "status", 400), 400)

    async def test_a_scene_that_changes_kind_loses_its_page_and_keeps_its_drawing(self):
        draft = await self.opened()
        saved, _ = await self.patch(draft.id, draft.version, [
            {"op": "update", "sceneId": "s2", "page": self.page(), "illustration": flow()}])
        switched, _ = await self.patch(draft.id, saved.version, [{"op": "update", "sceneId": "s2", "kind": "takeaway"}])
        self.assertEqual((switched.scenes[1]["page"], bool(switched.scenes[1]["illustration"])), (None, True))

    def test_the_patch_models_tell_absent_from_null(self):
        self.assertEqual(DraftPatch.model_validate({"version": 1}).model_fields_set, {"version"})
        self.assertIn("layoutSet", DraftPatch.model_validate({"version": 1, "layoutSet": None}).model_fields_set)
        op = UpdateScene.model_validate({"op": "update", "sceneId": "s1", "page": None})
        self.assertEqual(op.model_dump(exclude={"op", "sceneId"}, exclude_unset=True), {"page": None})

    def test_apply_ops_validates_a_scenes_design_without_the_courses_font(self):
        scenes = [{"id": "s1", "kind": "bullets", "heading": "H", "lines": ["a"], "narration": NARRATION, "cues": [0],
                   "seconds": 4, "sources": [], "origin": "ai"}]
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", page=self.page())], "agent")
        self.assertEqual(out[0]["page"]["id"], "pg-1")


class InternalApiTest(LessonDraftTest):
    """Learning reads the draft with the lesson's set for the build's style snapshot; batch drafting is gone."""

    def http(self):
        app = FastAPI()
        app.include_router(drafts_api.router)
        app.include_router(drafts_api.internal_router)
        app.add_exception_handler(ProblemDetailException, problem_detail_exception_handler)
        app.add_exception_handler(RequestValidationError, validation_exception_handler)

        async def db():
            async with self.sessions() as session:
                yield session

        app.dependency_overrides[get_db] = db
        app.dependency_overrides[current_user] = lambda: self.editor
        app.dependency_overrides[drafts_api.draft_reader] = lambda: None
        patcher = unittest.mock.patch.object(drafts_api, "service_client", self.client)
        patcher.start()
        self.addCleanup(patcher.stop)
        client = httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")
        self.addAsyncCleanup(client.aclose)
        return client

    async def test_the_internal_draft_carries_the_lesson_set_or_null(self):
        draft = await self.opened()
        http = self.http()
        body = (await http.get(f"/internal/lesson-drafts/{draft.id}")).json()
        self.assertIn("layoutSet", body)
        self.assertIsNone(body["layoutSet"])
        patched = await http.patch(f"/api/v1/assistant/instructor/lesson-drafts/{draft.id}",
                                   json={"version": draft.version, "layoutSet": reference("diagram")})
        self.assertEqual(patched.status_code, 200)
        body = (await http.get(f"/internal/lesson-drafts/{draft.id}")).json()
        self.assertEqual((body["layoutSet"]["id"], body["layoutSet"]["grid"], body["status"]),
                         ("diagram", {"cols": 24, "rows": 12}, "OPEN"))
        self.assertEqual(len(body["scenes"]), 3)
        undone = await http.patch(f"/api/v1/assistant/instructor/lesson-drafts/{draft.id}",
                                  json={"version": patched.json()["version"], "layoutSet": None})
        self.assertIsNone(undone.json()["layoutSet"])
        self.assertIsNone((await http.get(f"/internal/lesson-drafts/{draft.id}")).json()["layoutSet"])

    async def test_a_patch_with_a_page_and_a_set_goes_through_the_api_and_a_bad_set_is_a_400(self):
        draft = await self.opened()
        http = self.http()
        bad = copy.deepcopy(reference("cards"))
        region_of(variant_of(bad, "bullets"), "lines")["at"]["row"] = 1
        refused = await http.patch(f"/api/v1/assistant/instructor/lesson-drafts/{draft.id}",
                                   json={"version": draft.version, "layoutSet": bad})
        self.assertEqual(refused.status_code, 400)
        page = {k: v for k, v in variant_of(reference("cards"), "bullets", 0).items()}
        ok = await http.patch(f"/api/v1/assistant/instructor/lesson-drafts/{draft.id}", json={
            "version": draft.version, "ops": [{"op": "update", "sceneId": "s2", "page": page, "label": "Lưu ý"}]})
        self.assertEqual((ok.status_code, ok.json()["scenes"][1]["label"], ok.json()["scenes"][1]["page"]["id"]),
                         (200, "Lưu ý", "cd-grid"))

    def test_batch_and_direct_drafting_have_no_route_table_or_module_left(self):
        paths = {path: set(item) for path, item in main_app.openapi()["paths"].items()}
        self.assertNotIn("post", paths["/api/v1/assistant/instructor/lesson-drafts"])
        self.assertIn("get", paths["/api/v1/assistant/instructor/lesson-drafts"])
        self.assertFalse([p for p in paths if "lesson-draft-jobs" in p])
        self.assertNotIn("lesson_draft_job", Tables.metadata.tables)
        for module in ("job_service", "job_workflow"):
            with self.assertRaises(ImportError):
                __import__(f"app.lesson_drafts.{module}")
        from app.lesson_drafts import writer

        for gone in ("OUTLINER", "write_outline", "outline_prompt", "outline_problems", "scene_count"):
            self.assertFalse(hasattr(writer, gone), gone)
        from app.lesson_drafts import service

        self.assertFalse(hasattr(service, "_plan"))
        self.assertFalse(hasattr(service, "relayout_tracked"))
        self.assertFalse(hasattr(service.AgentDraftAccess, "relayout"))


class LessonToolsTest(StyleToolsBase):
    """design_lesson_layouts, design_scene_page and draw_scene_illustration, with the cards the web undoes from."""

    async def design(self, steps, model_steps, **turn):
        model, prompts = scripted(list(model_steps))
        self.layout_prompts = prompts
        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=model):
            return await self.turn(steps, **turn)

    @staticmethod
    def answer_set() -> dict:
        return {k: v for k, v in reference("cards").items() if k not in ("id", "grid")}

    def page_answer(self) -> dict:
        return {k: v for k, v in variant_of(reference("cards"), "bullets", 0).items() if k != "id"}

    async def stored(self, draft_id) -> LessonDraft:
        async with self.sessions() as db:
            return await db.get(LessonDraft, draft_id)

    async def test_the_lesson_set_is_written_to_the_draft_with_a_card_that_carries_before_and_after(self):
        draft = await self.opened()
        answer = "Mình đã cập nhật bố cục các cảnh."
        _, events, seen = await self.design([("design_lesson_layouts", {"request": "thẻ lớn"}), answer],
                                            [self.answer_set()])
        self.assertEqual(self.named(events, "done")[0]["answer"], answer)
        [card] = self.named(events, "style_changed")
        stored = await self.stored(draft.id)
        self.assertEqual((card["kind"], card["draftId"], card["version"], card["before"]),
                         ("lessonLayouts", draft.id, draft.version + 1, None))
        self.assertEqual((stored.version, stored.layout_set["name"], card["after"]), (draft.version + 1, "Thẻ mềm", stored.layout_set))
        self.assertEqual(card["after"]["grid"], {"cols": 24, "rows": 12})
        self.assertTrue(card["after"]["id"].startswith("cozx-"))
        # the course's style is never written: a lesson set lives in the draft
        self.assertEqual([c for c in self.learning.calls if c[0] == "PUT"], [])
        self.assertIn("lesson's own layouts are saved", self.told(seen))
        self.assertEqual(self.named(events, "artifact")[0]["version"], stored.version)
        self.assertIn("thẻ lớn", self.layout_prompts[0])

    async def test_a_second_set_shows_the_first_as_before_and_undo_is_a_patch_with_before(self):
        draft = await self.opened()
        await self.design([("design_lesson_layouts", {"request": "một"}), "Xong."], [self.answer_set()])
        _, events, _ = await self.design([("design_lesson_layouts", {"request": "hai"}), "Xong."],
                                         [self.answer_set()], key="k2")
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["before"]["name"], "Thẻ mềm")
        stored = await self.stored(draft.id)
        self.assertEqual(card["version"], stored.version)
        async with self.sessions() as db:
            undone, _ = await LessonDraftService(db, self.client).patch(
                self.editor, draft.id, DraftPatch.model_validate({"version": card["version"], "layoutSet": card["before"]}))
        self.assertEqual(undone.layout_set, card["before"])

    async def test_anyone_who_can_edit_the_lesson_may_ask_not_only_the_owner_or_a_manager(self):
        draft = await self.opened()
        self.learning.put_status = 403
        _, events, _ = await self.design([("design_lesson_layouts", {"request": "x"}), "Xong."], [self.answer_set()])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        self.assertIsNotNone((await self.stored(draft.id)).layout_set)

    async def test_a_template_course_a_missing_draft_and_a_set_that_never_passes_change_nothing(self):
        draft = await self.opened()
        self.learning.source, self.learning.version = "TEMPLATE", 2
        for tool, args in (("design_lesson_layouts", {"request": "x"}),
                           ("design_scene_page", {"scene_id": "s2", "request": "x"}),
                           ("draw_scene_illustration", {"scene_id": "s2", "request": "ba bước"})):
            with self.subTest(tool=tool):
                _, events, seen = await self.design([(tool, args), "Xong."], [], key=f"t-{tool}")
                self.assertEqual((self.named(events, "style_changed"), self.layout_prompts), ([], []))
                self.assertIn("PowerPoint template", self.told(seen))
        self.learning.source, self.learning.version = "COZX", 1
        broken = self.answer_set()
        region_of(variant_of(broken, "bullets"), "lines")["at"]["row"] = 1
        _, events, seen = await self.design([("design_lesson_layouts", {"request": "x"}), "Xong."], [broken, broken, broken], key="k9")
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("the lesson keeps the layouts it has", self.told(seen))
        self.assertIsNone((await self.stored(draft.id)).layout_set)

    # TC-AIS-10-03
    async def test_recalling_a_previous_edit_does_not_repeat_the_write(self):
        draft = await self.opened()
        first, events, _ = await self.design(
            [("design_scene_page", {"scene_id": "s2", "request": "mỗi ý một thẻ"}), "Mình đã sửa cảnh 2."],
            [self.page_answer()])
        [change] = self.named(events, "style_changed")
        recap = "Ở lượt trước, mình đã sửa bố cục cảnh 2 thành lưới thẻ."
        _, events, seen = await self.turn([recap], message="Ở lượt trước bạn đã sửa gì?",
                                          session_id=first.session_id, key="recap")
        self.assertEqual(self.named(events, "done")[0]["answer"], recap)
        self.assertEqual(len(seen), 1)
        self.assertEqual(self.named(events, "tool_start"), [])
        self.assertEqual((await self.stored(draft.id)).version, change["version"])

    async def test_the_scene_page_is_written_to_the_scene_with_a_card(self):
        draft = await self.opened()
        answer = "Mình đã sửa bố cục cảnh 2."
        _, events, seen = await self.design([("design_scene_page", {"scene_id": "s2", "request": "mỗi ý một thẻ"}), answer],
                                            [self.page_answer()])
        self.assertEqual(self.named(events, "done")[0]["answer"], answer)
        [card] = self.named(events, "style_changed")
        stored = await self.stored(draft.id)
        self.assertEqual({k: card[k] for k in ("kind", "draftId", "sceneId", "version", "before")},
                         {"kind": "scenePage", "draftId": draft.id, "sceneId": "s2", "version": stored.version,
                          "before": None})
        page = stored.scenes[1]["page"]
        self.assertEqual((card["after"], page["name"], page["id"].startswith("pg-")), (page, "Lưới thẻ", True))
        self.assertIsNone(stored.scenes[0]["page"])
        # the scene's own text is what the page was fitted to
        self.assertIn("THE SCENE", self.layout_prompts[0])
        self.assertIn("Cột lọc đứng đầu", self.layout_prompts[0])
        self.assertIn("own page is saved", self.told(seen))
        # undo: the card's before is null, so saving it removes the scene's page and leaves the others alone
        async with self.sessions() as db:
            undone, _ = await LessonDraftService(db, self.client).patch(
                self.editor, draft.id, DraftPatch.model_validate({"version": card["version"], "ops": [
                    {"op": "update", "sceneId": "s2", "page": None}]}))
        self.assertEqual([s.get("page") for s in undone.scenes], [None, None, None])

    async def test_a_page_with_an_illustration_region_for_a_scene_without_one_is_sent_back(self):
        draft = await self.opened()
        with_picture = self.page_answer()
        with_picture["regions"].append({"role": "illustration", "at": at(17, 4, 8, 8)})
        region_of(with_picture, "lines")["at"]["colSpan"] = 15
        _, events, _ = await self.design([("design_scene_page", {"scene_id": "s2", "request": "x"}), "Xong."],
                                         [with_picture, self.page_answer()])
        self.assertEqual(len(self.layout_prompts), 2)
        self.assertIn("scene has no illustration", self.layout_prompts[1])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        self.assertIsNotNone((await self.stored(draft.id)).scenes[1]["page"])

    async def test_a_scene_that_is_not_in_the_draft_is_sent_back_to_the_model(self):
        await self.opened()
        _, events, seen = await self.design([("design_scene_page", {"scene_id": "zz", "request": "x"}),
                                             ("design_scene_page", {"scene_id": "s2", "request": "x"}), "Xong."],
                                            [self.page_answer()])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        self.assertIn("No written scene zz", str(seen[1][-1].parts[0].content))

    async def test_a_drawing_is_stored_on_the_scene_and_a_card_is_not_needed_to_remove_it(self):
        draft = await self.opened()
        self.learning.style = {**DEFAULT, "layoutSet": {**reference("diagram"), "id": "cozx-d"}}
        self.learning.version, self.learning.source = 1, "COZX"
        answer = "Mình đã thêm hình minh họa cho cảnh 2."
        _, events, seen = await self.design(
            [("draw_scene_illustration", {"scene_id": "s2", "request": "ba bước"}), answer], [as_answer(flow())])
        self.assertEqual(self.named(events, "done")[0]["answer"], answer)
        self.assertEqual(self.named(events, "changed"), [])
        stored = await self.stored(draft.id)
        self.assertEqual(stored.scenes[1]["illustration"]["idea"], flow()["idea"])
        # the scene's slot-1 has no illustration region in this set: it moves to the first variant that has one
        hints = hints_of(reference("diagram"))["bullets"]
        wanted = next(i + 1 for i, v in enumerate(hints) if v["illustration"])
        self.assertEqual(stored.scenes[1]["layout"], f"slot-{wanted}")
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Say in one sentence", self.told(seen))
        self.assertEqual(self.named(events, "artifact")[0]["version"], stored.version)
        # removing it is an ordinary edit
        steps = [("lesson_draft_edit", {"draft_id": draft.id, "version": stored.version,
                                        "ops": [{"op": "update", "sceneId": "s2", "illustration": None, "page": None}]}),
                 "Xong."]
        await self.turn(steps, key="k2")
        self.assertIsNone((await self.stored(draft.id)).scenes[1]["illustration"])

    async def test_without_a_variant_that_has_an_illustration_region_the_tool_says_it_will_not_show(self):
        await self.opened()
        _, _, seen = await self.design([("draw_scene_illustration", {"scene_id": "s2", "request": "ba bước"}), "Xong."], [as_answer(flow())])
        self.assertIn("will not show", self.told(seen))

    async def test_a_drawing_that_never_passes_is_not_stored_and_an_empty_request_is_sent_back(self):
        draft = await self.opened()
        bad = {"idea": "hỏng", "nodes": [{"shape": "circle", "cx": 5, "cy": 5, "r": 2, "fill": "ink", "stroke": "none"},
                                         {"shape": "circle", "cx": 500, "cy": 5, "r": 2, "fill": "ink"}]}
        _, events, seen = await self.design([("draw_scene_illustration", {"scene_id": "s2", "request": "ba bước"}), "Xong."],
                                            [bad, bad])
        self.assertIsNone((await self.stored(draft.id)).scenes[1]["illustration"])
        self.assertIn("did not pass the check", self.told(seen))
        _, _, seen = await self.design([("draw_scene_illustration", {"scene_id": "s2", "request": " "}),
                                        ("draw_scene_illustration", {"scene_id": "s2", "request": "ba bước"}), "Xong."],
                                       [as_answer(flow())], key="k2")
        self.assertIn("Say what the illustration should show", str(seen[1][-1].parts[0].content))

    async def test_a_stale_draft_asks_the_model_to_read_it_again(self):
        draft = await self.opened()
        model, _ = scripted([self.answer_set()])

        async def stale(*args, **kwargs):
            raise ProblemDetailException(409, "CONFLICT", "changed")

        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=model), \
                patch("app.lesson_drafts.service.AgentDraftAccess.set_layout_set", stale):
            _, events, seen = await self.turn([("design_lesson_layouts", {"request": "x"}), "Xong."])
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("CONFLICT", self.told(seen))
        self.assertIsNone((await self.stored(draft.id)).layout_set)

    async def test_the_inner_calls_run_on_the_turns_model_and_spend_its_tokens(self):
        from app.sessions.entities import AgentTurn

        await self.opened()

        async def respond(messages, info):
            return ModelResponse(parts=[TextPart(json.dumps(self.page_answer(), ensure_ascii=False))],
                                 usage=RequestUsage(input_tokens=30_000, output_tokens=6_000))

        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=FunctionModel(function=respond)):
            await self.turn([("design_scene_page", {"scene_id": "s2", "request": "x"}), "Xong."])
        async with self.sessions() as db:
            turn = (await db.scalars(select(AgentTurn))).all()[-1]
        self.assertGreaterEqual((turn.input_tokens, turn.output_tokens), (30_000, 6_000))

    async def test_the_capability_offers_the_new_tools_and_says_to_use_them_only_when_asked(self):
        from app.agent.registry import registry
        from app.capabilities.instructor.lesson_author import LOOK_INSTRUCTIONS

        capability = registry.get("instructor.lesson_author")
        self.assertTrue({"design_lesson_layouts", "design_scene_page", "draw_scene_illustration"}
                        <= set(capability.toolset.tools))
        for expected in ("design_lesson_layouts", "design_scene_page", "draw_scene_illustration",
                         "anyone who can edit the lesson", "never design or change layouts", "slot per scene"):
            self.assertIn(expected, LOOK_INSTRUCTIONS.lower().replace("\n", " "))


class StartHintsTest(StyleToolsBase):
    """lesson_draft_start reads the course's style with the user's token and keeps what the job needs on the draft."""

    async def start(self):
        prepared, events, _ = await self.turn([("propose_scene_outline", OUTLINE_FOR_CHAT), "Bạn xem dàn ý nhé."])
        [outline] = self.named(events, "outline")
        await self.turn([("lesson_draft_start", {"outline_id": outline["id"]}), "Mình đang viết."], message="Duyệt",
                        session_id=prepared.session_id, key="k2", approve=outline["id"])
        [draft_id] = self.started
        async with self.sessions() as db:
            return await db.get(LessonDraft, draft_id)

    async def test_the_courses_set_goes_with_the_draft_as_variant_hints(self):
        self.learning.style = {**DEFAULT, "layoutSet": {**reference("diagram"), "id": "cozx-d"}}
        self.learning.version, self.learning.source = 1, "COZX"
        draft = await self.start()
        self.assertEqual(draft.layout_hints, hints_of(reference("diagram")))
        self.assertTrue(any(v["illustration"] for v in draft.layout_hints["bullets"]))
        self.assertTrue(all(v["useWhen"] and v["name"] for vs in draft.layout_hints.values() for v in vs))

    async def test_a_course_without_a_set_sends_no_hints(self):
        self.learning.version, self.learning.source = 1, "COZX"
        self.assertIsNone((await self.start()).layout_hints)

    async def test_a_template_course_sends_no_hints(self):
        self.learning.style = {**DEFAULT, "layoutSet": {**reference("diagram"), "id": "cozx-d"}}
        self.learning.version, self.learning.source = 1, "TEMPLATE"
        self.assertIsNone((await self.start()).layout_hints)


OUTLINE_FOR_CHAT = {"title": "Lỗi đánh chỉ mục", "items": [{"kind": "title", "title": "Lỗi đánh chỉ mục", "seconds": 20},
                                                             {"kind": "bullets", "title": "Thứ tự cột", "seconds": 40},
                                                             {"kind": "takeaway", "title": "Ghi nhớ", "seconds": 15}]}


class PagePromptTest(unittest.IsolatedAsyncioTestCase):
    SCENE = {"kind": "bullets", "heading": "Ba bước lọc", "lines": ["Lọc", "Sắp xếp"], "label": "Bước 1"}

    def test_the_page_prompt_carries_the_scene_the_guide_and_the_request(self):
        prompt = page_prompt(self.SCENE, "mỗi ý một thẻ", "Cơ sở dữ liệu", DEFAULT)
        for expected in ("DESIGN GUIDE", "METRICS", "THE SCENE", "Ba bước lọc", "label: Bước 1", "it has no illustration",
                         "mỗi ý một thẻ", "Cơ sở dữ liệu"):
            self.assertIn(expected, prompt)
        self.assertIn("it has an illustration", page_prompt({**self.SCENE, "illustration": flow()}, "", "x", DEFAULT))

    async def test_design_page_returns_one_variant_with_an_id_and_sends_a_bad_one_back(self):
        good = {k: v for k, v in variant_of(reference("cards"), "bullets", 0).items() if k != "id"}
        model, prompts = scripted([good])
        designed = await design_page("bullets", "x", self.SCENE, "Cơ sở dữ liệu", DEFAULT, model, RunUsage())
        self.assertEqual((designed.problems, designed.attempts, designed.layout_set["id"][:3]), ([], 1, "pg-"))
        bad = copy.deepcopy(good)
        region_of(bad, "lines")["at"]["row"] = 1
        model, prompts = scripted([bad, good])
        designed = await design_page("bullets", "x", self.SCENE, "Cơ sở dữ liệu", DEFAULT, model, RunUsage())
        self.assertEqual((designed.attempts, designed.problems), (2, []))
        self.assertIn("text over text", prompts[1])
        model, _ = scripted([bad, bad, bad])
        designed = await design_page("bullets", "x", self.SCENE, "Cơ sở dữ liệu", DEFAULT, model, RunUsage())
        self.assertIsNone(designed.layout_set)

    def test_the_scene_prompt_says_which_slots_there_are(self):
        outline = [{"id": "s1", "kind": "bullets", "heading": "H", "seconds": 30}]
        prompt = scene_prompt("b", "vi", "VIDEO", outline, 0, "", [Passage("P1", "m", "f", "x")])
        self.assertIn("set `slot` to the number", prompt)


if __name__ == "__main__":
    unittest.main()
