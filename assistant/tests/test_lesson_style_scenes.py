"""Cues, code steps and layouts of a scene (spec ai-lesson-styles, UC-AIS-05; BR-AIS-15, 16, 18)."""

import json
import unittest
from pathlib import Path

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from pydantic import ValidationError
from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import AgentInfo, FunctionModel

from app.core.problem import ProblemDetailException
from app.lesson_drafts.alignment import aligned, in_order, literal_problems, match_cues, says
from app.lesson_drafts.beats import compose, join_beats
from app.lesson_drafts.cues import even_cues, even_steps, keep_cues, keep_steps
from app.lesson_drafts.layouts import applicable, family_a_hints, hints_of, settle_slot, slot_for, slot_of
from app.lesson_drafts.schemas import CodeStep, Scene, SceneContent, UpdateScene
from app.lesson_drafts.sentences import split_sentences
from app.lesson_drafts.service import apply_ops
from app.lesson_drafts.writer import scene_prompt, write_scene
from tests.test_lesson_drafts import script, writer


FIXTURE = Path(__file__).resolve().parents[2] / "contracts" / "lesson-style" / "sentences.fixture.json"
NARRATION = "Đầu tiên ta mở bảng. Sau đó lọc theo ngày. Cuối cùng sắp xếp kết quả."
CODE = "SELECT *\nFROM orders\nWHERE day = 1\nORDER BY id;"


def scene(kind="bullets", sid="s1", **fields) -> dict:
    base = {"id": sid, "kind": kind, "heading": "Tiêu đề", "narration": NARRATION}
    if kind == "compare":
        base["columns"] = [{"title": "A", "items": ["x"]}, {"title": "B", "items": ["y"]}]
    if kind == "code":
        base["code"] = CODE
    return Scene.model_validate({**base, **fields}).model_dump()


class SentencesTest(unittest.TestCase):
    def test_every_case_of_the_shared_fixture_splits_like_render(self):
        cases = json.loads(FIXTURE.read_text(encoding="utf-8"))["cases"]
        self.assertGreaterEqual(len(cases), 8)
        for case in cases:
            with self.subTest(text=case["text"]):
                self.assertEqual(split_sentences(case["text"]), case["sentences"])

    def test_nothing_to_split_and_whitespace(self):
        self.assertEqual(split_sentences(" \n\t "), [])
        self.assertEqual(split_sentences("Một.\n\n  Hai."), ["Một.", "Hai."])


class SchemaTest(unittest.TestCase):
    def test_an_old_scene_without_cues_steps_or_layout_loads(self):
        old = {"id": "s1", "kind": "bullets", "heading": "H", "lines": ["a"], "narration": "x", "seconds": 4,
               "sources": [], "origin": "ai"}
        loaded = Scene.model_validate(old)
        self.assertEqual((loaded.layout, loaded.cues, loaded.steps, loaded.layoutBy), (None, None, None, None))

    def test_cues_one_per_line_each_inside_the_narration(self):
        ok = SceneContent.model_validate({"kind": "bullets", "heading": "H", "lines": ["a", "b"], "cues": [0, None],
                                          "narration": NARRATION})
        self.assertEqual(ok.cues, [0, None])
        for cues in ([0], [0, 3]):
            with self.subTest(cues=cues), self.assertRaises(ValidationError):
                SceneContent.model_validate({"kind": "bullets", "heading": "H", "lines": ["a", "b"], "cues": cues,
                                             "narration": NARRATION})

    def test_a_layout_belongs_to_its_kind(self):
        SceneContent.model_validate({"kind": "bullets", "heading": "H", "layout": "spotlight"})
        with self.assertRaises(ValidationError) as raised:
            SceneContent.model_validate({"kind": "bullets", "heading": "H", "layout": "wide"})
        self.assertIn("list or spotlight", str(raised.exception))

    def test_steps_are_for_code_and_point_inside_the_code_and_narration(self):
        base = {"kind": "code", "heading": "H", "code": CODE, "lines": ["x"], "narration": NARRATION}
        good = [{"action": "type", "line": 0, "cue": 0}, {"action": "focus", "line": 2, "text": "day = 1",
                                                          "label": "điều kiện", "cue": 1}]
        self.assertEqual(len(SceneContent.model_validate({**base, "steps": good}).steps), 2)
        bad = {
            "line past the code": {"action": "type", "line": 4, "cue": 0},
            "cue past the narration": {"action": "type", "line": 0, "cue": 3},
            "focus text not in its line": {"action": "focus", "line": 0, "text": "WHERE", "cue": 0},
            "focus without text": {"action": "focus", "line": 0, "cue": 0},
        }
        for name, step in bad.items():
            with self.subTest(name), self.assertRaises(ValidationError):
                SceneContent.model_validate({**base, "steps": [step]})
        with self.assertRaises(ValidationError):
            SceneContent.model_validate({**base, "steps": [{"action": "type", "line": 0, "cue": 0}] * 25})
        with self.assertRaises(ValidationError):
            SceneContent.model_validate({**base, "steps": [{"action": "focus", "line": 0, "text": "SELECT",
                                                            "label": "x" * 41, "cue": 0}]})
        with self.assertRaises(ValidationError):
            SceneContent.model_validate({"kind": "bullets", "heading": "H", "narration": NARRATION,
                                         "steps": [{"action": "type", "line": 0, "cue": 0}]})

    def test_a_step_is_stored_without_empty_fields(self):
        stored = Scene.model_validate(scene("code", steps=[{"action": "type", "line": 0, "cue": 0}])).model_dump()
        self.assertEqual(stored["steps"], [{"action": "type", "line": 0, "cue": 0}])
        self.assertEqual(CodeStep(action="focus", line=1, text="FROM", label="bảng", cue=1).model_dump(),
                         {"action": "focus", "line": 1, "text": "FROM", "label": "bảng", "cue": 1})


class FallbackTest(unittest.TestCase):
    def test_lines_spread_over_the_sentences(self):
        self.assertEqual(even_cues(["a", "b", "c"], NARRATION), [0, 1, 2])
        self.assertEqual(even_cues(["a", "b"], NARRATION), [0, 1])
        self.assertEqual(even_cues(["a", "b", "c", "d", "e", "f"], NARRATION), [0, 0, 1, 1, 2, 2])
        self.assertEqual(even_cues(["a", "b"], ""), [None, None])
        self.assertIsNone(even_cues([], NARRATION))

    def test_a_long_sample_keeps_evenly_spaced_lines_and_its_last(self):
        code = "\n".join(f"x{i} = {i}" for i in range(40))
        steps = even_steps(code, NARRATION)
        self.assertEqual((len(steps), steps[-1]["line"]), (24, 39))
        self.assertIsNone(even_steps(CODE, ""))

    def test_after_an_edit_cues_past_the_end_are_null_and_steps_that_still_fit_stay(self):
        self.assertEqual(keep_cues([0, 2, None], ["a", "b", "c"], "Một câu thôi."), [0, None, None])
        self.assertEqual(keep_cues([0], ["a", "b"], NARRATION), [0, 1])
        steps = [{"action": "type", "line": 0, "cue": 2}, {"action": "type", "line": 8, "cue": 0},
                 {"action": "focus", "line": 1, "text": "gone", "cue": 0}]
        self.assertEqual(keep_steps(steps, CODE, "Một. Hai."), [{"action": "type", "line": 0, "cue": 1}])


def scene_model(answer: dict) -> FunctionModel:
    async def respond(messages, info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[TextPart(json.dumps(answer, ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="scene-writer")


async def written(kind: str, answer: dict, heading="Thứ tự cột"):
    outline = [{"id": "s1", "kind": kind, "heading": heading, "seconds": 30}]
    scene_, problems, _ = await write_scene("brief", "vi", "VIDEO", outline, 0, "", [], scene_model(answer), RunUsage(), 30)
    assert scene_ is not None, problems
    return scene_


class BeatsTest(unittest.TestCase):
    """Narration composed from the beats the model wrote: each cue is its beat's first sentence (BR-AIS-15)."""

    def test_each_beat_starts_where_the_sentences_before_it_end(self):
        narration, starts = join_beats(["Mở đầu. Hai câu.", "", "lọc trước", "Rồi sắp xếp! Xong."])
        self.assertEqual(narration, "Mở đầu. Hai câu. Lọc trước. Rồi sắp xếp! Xong.")
        self.assertEqual(starts, [0, None, 2, 3])
        self.assertEqual(split_sentences(narration)[2], "Lọc trước.")

    def test_bullets_are_said_in_screen_order_whatever_the_words(self):
        part = {"intro": "Ba điều cần nhớ.",
                "points": [{"line": "Lọc trước khi sắp xếp", "say": "Đầu tiên, lọc trước rồi mới sắp xếp."},
                           {"line": "WHERE lọc dòng", "say": "WHERE giữ lại những dòng thoả điều kiện. Nó chạy sớm."},
                           {"line": "ORDER BY sắp xếp", "say": "Cuối cùng ORDER BY sắp xếp kết quả."}],
                "outro": "Vậy là xong."}
        content, problems = compose("takeaway", part)
        self.assertEqual(problems, [])
        self.assertEqual(content["lines"], ["Lọc trước khi sắp xếp", "WHERE lọc dòng", "ORDER BY sắp xếp"])
        self.assertEqual(content["cues"], [1, 2, 4])
        self.assertEqual(aligned(content | {"kind": "takeaway"}), (3, 3))
        self.assertTrue(in_order(content))

    def test_words_that_do_not_say_their_line_come_back_as_problems(self):
        part = {"points": [{"line": "Lọc trước", "say": "WHERE giữ lại dòng."}, {"line": "Sắp xếp", "say": ""}]}
        content, problems = compose("bullets", part)
        self.assertEqual(len(problems), 2)
        self.assertIn("Line 1", problems[0])
        self.assertIn("nothing said", problems[1])
        # the scene still fits: a line with nothing said comes in at the start
        self.assertEqual(content["cues"], [0, None])

    # TC-AIS-05-02
    def test_a_code_walk_types_its_lines_on_its_own_sentence_and_highlights_after(self):
        part = {"intro": "Xem câu lệnh.", "notice": {"line": "Chú ý WHERE", "say": "Chú ý mệnh đề WHERE."},
                "code": CODE + "\n",
                "walk": [{"to_line": 2, "say": "Ta chọn mọi cột từ bảng orders."},
                         {"to_line": 4, "say": "Rồi lọc theo ngày và sắp xếp."}],
                "focus": [{"line": 2, "text": "day = 1", "label": "điều kiện lọc", "say": "Điều kiện day bằng 1 lọc ngày."}]}
        content, problems = compose("code", part)
        self.assertEqual(problems, [])
        self.assertEqual(content["cues"], [1])
        self.assertEqual(content["steps"], [{"action": "type", "line": 0, "cue": 2}, {"action": "type", "line": 1, "cue": 2},
                                            {"action": "type", "line": 2, "cue": 3}, {"action": "type", "line": 3, "cue": 3},
                                            {"action": "focus", "line": 2, "text": "day = 1", "label": "điều kiện lọc",
                                             "cue": 4}])
        # no result table or run output is stored with a code scene
        self.assertFalse({"result", "output", "table", "rows"} & set(content))
        Scene.model_validate({"id": "s1", "kind": "code", "heading": "H", **content, "columns": None})

    def test_a_short_or_backward_walk_is_finished_and_reported(self):
        part = {"notice": {"line": "Chú ý", "say": "Chú ý."}, "code": CODE,
                "walk": [{"to_line": 2, "say": "Hai dòng đầu."}, {"to_line": 1, "say": "Lùi lại."}],
                "focus": [{"line": 1, "text": "ORDER BY", "say": "ORDER BY sắp xếp."}]}
        content, problems = compose("code", part)
        self.assertEqual([s["line"] for s in content["steps"] if s["action"] == "type"], [0, 1, 2, 3])
        # the highlight's text is on line 4, not 1: the exact match is the line it meant
        self.assertEqual(content["steps"][-1]["line"], 3)
        self.assertTrue(any("goes to line 1" in p for p in problems))
        self.assertTrue(any("stops at line 2" in p for p in problems))

    def test_a_notice_line_that_repeats_the_code_is_a_problem(self):
        part = {"notice": {"line": "SELECT * FROM orders ORDER BY id", "say": "Ta sắp xếp orders theo id."},
                "code": "SELECT * FROM orders ORDER BY id;", "walk": [{"to_line": 1, "say": "Câu lệnh sắp xếp."}]}
        content, problems = compose("code", part)
        self.assertTrue(any("repeats the code" in p for p in problems))
        self.assertEqual(content["lines"], [])

    def test_a_compare_says_its_columns_in_order(self):
        part = {"intro": "So sánh.", "columns": [{"title": "WHERE", "items": ["lọc dòng"], "say": "WHERE lọc dòng."},
                                                {"title": "HAVING", "items": ["lọc nhóm"], "say": "Còn HAVING lọc nhóm."}]}
        content, problems = compose("compare", part)
        self.assertEqual((problems, content["narration"]), ([], "So sánh. WHERE lọc dòng. Còn HAVING lọc nhóm."))
        self.assertEqual(content["columns"][1], {"title": "HAVING", "items": ["lọc nhóm"]})

    def test_values_the_code_does_not_hold_and_a_fixed_date_called_today(self):
        code = "SELECT * FROM orders WHERE day = '2023-10-27' AND total > 500;"
        self.assertEqual(literal_problems(code, "Lọc đơn ngày 27/10/2023 trên 500."), [])
        self.assertEqual(len(literal_problems(code, "Lọc các đơn hôm nay trên 600.")), 2)
        self.assertEqual(literal_problems("WHERE day = CURDATE()", "Lọc đơn hôm nay."), [])

    def test_a_shown_text_and_its_words_share_a_content_word(self):
        self.assertTrue(says("ORDER BY sắp xếp", "rồi order by"))
        self.assertFalse(says("Lọc trước", "và của là"))
        self.assertTrue(says("→ ?", "bất kỳ"))

    def test_the_metric_misses_a_line_shown_on_a_sentence_that_speaks_another(self):
        # the takeaway of the 2026-11-29 video: lines spread evenly over words written as one block
        narration = ("Hãy nhớ ba quy tắc. Thứ nhất, dùng WHERE để lọc dòng trước khi xử lý. Thứ hai, ORDER BY "
                     "trình bày kết quả. Cuối cùng, kết hợp cả hai.")
        stored = {"kind": "takeaway", "lines": ["Lọc trước, sắp xếp sau", "WHERE chọn lọc", "ORDER BY trình bày"],
                  "narration": narration, "cues": [0, 1, 2]}
        self.assertEqual(aligned(stored), (2, 3))
        self.assertEqual(aligned({**stored, "cues": [1, 1, 2]}), (3, 3))

    def test_narration_written_as_one_block_is_matched_line_by_line_in_order(self):
        narration = "Hôm nay ta học ba ý. WHERE lọc dòng. ORDER BY sắp xếp. Và nhớ lọc trước."
        self.assertEqual(match_cues(["WHERE", "ORDER BY", "Lọc trước"], narration), [1, 2, 3])
        # a line no sentence says keeps its even share, never before the line above it
        self.assertEqual(match_cues(["WHERE", "zzz"], narration), [1, 2])
        self.assertIsNone(match_cues([], narration))


def scene_model(answers: list[dict]) -> FunctionModel:
    async def respond(messages, info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[TextPart(json.dumps(answers.pop(0) if len(answers) > 1 else answers[0],
                                                        ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="scene-writer")


async def written(kind: str, *answers: dict, heading="Thứ tự cột"):
    outline = [{"id": "s1", "kind": kind, "heading": heading, "seconds": 30}]
    scene_, problems, _ = await write_scene("brief", "vi", "VIDEO", outline, 0, "", [], scene_model(list(answers)),
                                         RunUsage(), 30)
    assert scene_ is not None, problems
    return scene_


GOOD = {"points": [{"line": "Mở bảng", "say": "Đầu tiên ta mở bảng."}, {"line": "Lọc ngày", "say": "Sau đó lọc theo ngày."},
                   {"line": "Sắp xếp", "say": "Cuối cùng sắp xếp kết quả."}], "citations": []}


class SceneWriterTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_prompt_asks_for_words_per_line_and_a_walk(self):
        outline = [{"id": "s1", "kind": "bullets", "heading": "H", "seconds": 30},
                   {"id": "s2", "kind": "code", "heading": "C", "seconds": 30}]
        self.assertIn("Each point's `say`", scene_prompt("b", "vi", "VIDEO", outline, 0, "", []))
        prompt = scene_prompt("b", "vi", "VIDEO", outline, 1, "", [])
        self.assertIn("walk: top to bottom", prompt)

    async def test_bullets_are_cued_on_their_own_words(self):
        result = await written("bullets", GOOD)
        self.assertEqual((result.narration, result.cues), (NARRATION, [0, 1, 2]))
        self.assertIsNone(result.steps)

    async def test_words_off_their_line_are_sent_back_once_and_the_better_answer_kept(self):
        off = {"points": [{"line": "Mở bảng", "say": "Sắp xếp kết quả."}, {"line": "Lọc ngày", "say": "Mở bảng."}],
               "citations": []}
        model = scene_model([off, GOOD])
        outline = [{"id": "s1", "kind": "bullets", "heading": "H", "seconds": 30}]
        result, _, _ = await write_scene("b", "vi", "VIDEO", outline, 0, "", [], model, RunUsage(), 30)
        self.assertEqual(result.lines, ["Mở bảng", "Lọc ngày", "Sắp xếp"])
        # a retry no better than the first answer keeps the first: a draft is never failed for wording
        kept = await written("bullets", off, off)
        self.assertEqual(kept.lines, ["Mở bảng", "Lọc ngày"])

    async def test_a_title_cues_its_subtitle(self):
        result = await written("title", {"subtitle": "Cho người mới", "intro": NARRATION, "citations": []},
                               heading="Lọc dữ liệu")
        self.assertEqual((result.lines, result.cues), (["Cho người mới"], [0]))

    async def test_a_code_scene_types_by_walk_and_highlights_on_its_words(self):
        answer = {"notice": {"line": "Chú ý WHERE", "say": "Chú ý WHERE."}, "code": CODE,
                  "walk": [{"to_line": 2, "say": "Ta mở bảng orders."}, {"to_line": 4, "say": "Rồi lọc ngày và sắp xếp theo id."}],
                  "focus": [{"line": 3, "text": "day = 1", "label": "điều kiện lọc", "say": "Điều kiện lọc day bằng 1."}],
                  "citations": []}
        result = await written("code", answer)
        stored = result.model_dump()["steps"]
        self.assertEqual([(s["line"], s["cue"]) for s in stored], [(0, 1), (1, 1), (2, 2), (3, 2), (2, 3)])
        self.assertEqual(result.cues, [0])


SET = {"id": "x", "name": "X", "variants": {
    "title": [{"id": "x-a", "name": "A", "useWhen": "an opening", "regions": []}],
    "bullets": [{"id": "x-b1", "name": "Lưới", "useWhen": "four short points", "regions": []},
                {"id": "x-b2", "name": "Hình", "useWhen": "points a diagram explains",
                 "regions": [{"role": "illustration"}]}]}}


class SlotTest(unittest.TestCase):
    def test_a_slot_is_the_models_pick_and_anything_out_of_range_is_slot_1(self):
        self.assertEqual([slot_for(n, 3) for n in (1, 3, 4, 0, None, -1)],
                         ["slot-1", "slot-3", "slot-1", "slot-1", "slot-1", "slot-1"])
        self.assertEqual((slot_of("slot-2"), slot_of("slot-0"), slot_of("a-list"), slot_of(None)), (2, None, None, None))

    def test_the_variants_that_apply_are_the_lessons_set_then_the_courses_then_family_a(self):
        course = hints_of(SET)
        lesson = {**SET, "variants": {"title": [{"id": "l-a", "name": "L", "useWhen": "x", "regions": []}]}}
        self.assertEqual([v["id"] for v in applicable(lesson, course)["title"]], ["l-a"])
        # a kind the lesson's set has no variants for takes family A's, not the course's
        self.assertEqual([v["id"] for v in applicable(lesson, course)["bullets"]], ["a-list", "a-spotlight"])
        self.assertEqual([v["id"] for v in applicable(None, course)["bullets"]], ["x-b1", "x-b2"])
        self.assertEqual(applicable(None, course)["code"], family_a_hints()["code"])
        self.assertEqual({k: len(v) for k, v in applicable(None, None).items()}, {k: 2 for k in applicable(None, None)})

    def test_hints_carry_the_name_the_use_when_and_whether_there_is_an_illustration_region(self):
        self.assertEqual(hints_of(SET)["bullets"][1],
                         {"id": "x-b2", "name": "Hình", "useWhen": "points a diagram explains", "illustration": True})
        self.assertIsNone(hints_of(None))
        self.assertIsNone(hints_of({"variants": {}}))

    def test_family_a_hints_come_with_their_use_when_from_the_contract(self):
        self.assertTrue(all(v["useWhen"] for vs in family_a_hints().values() for v in vs))

    def test_a_slot_and_its_picture_are_kept_in_step(self):
        options = hints_of(SET)["bullets"]
        # no drawing, and the slot has an illustration region: the first slot without one
        self.assertEqual(settle_slot("slot-2", options, False), "slot-1")
        # a drawing, and the slot has no region: the first slot with one
        self.assertEqual(settle_slot("slot-1", options, True), "slot-2")
        self.assertEqual(settle_slot("slot-1", options, False), "slot-1")
        # an author's own id and an out-of-range slot are left alone
        self.assertEqual(settle_slot("x-b2", options, False), "x-b2")
        self.assertEqual(settle_slot("slot-5", options, False), "slot-5")
        # nothing to switch to
        self.assertEqual(settle_slot("slot-1", [{"illustration": False}], True), "slot-1")


class EditTest(unittest.TestCase):
    def test_an_edit_leaves_every_scenes_slot_as_it_was(self):
        scenes = [scene("bullets", sid=f"s{i}", lines=["a"], cues=[0], layout=f"slot-{i + 1}") for i in range(3)]
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s0", heading="Mới")], "agent")
        self.assertEqual([s["layout"] for s in out], ["slot-1", "slot-2", "slot-3"])

    def test_an_author_edit_keeps_cues_and_nulls_those_past_the_last_sentence(self):
        scenes = [scene("bullets", lines=["a", "b", "c"], cues=[0, 1, 2])]
        op = UpdateScene(op="update", sceneId="s1", narration="Chỉ còn một câu. Và một câu nữa.")
        out, _ = apply_ops(scenes, [op], "instructor")
        self.assertEqual(out[0]["cues"], [0, 1, None])
        self.assertEqual(out[0]["origin"], "instructor")

    def test_cozx_rewriting_the_lines_spreads_the_cues_again(self):
        scenes = [scene("bullets", lines=["a", "b"], cues=[0, 1])]
        op = UpdateScene(op="update", sceneId="s1", lines=["x", "y", "z"])
        out, _ = apply_ops(scenes, [op], "agent")
        self.assertEqual(out[0]["cues"], [0, 1, 2])
        # the same lines reworded: the sentences did not change, so the cues stay
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", lines=["x2", "y2"])], "agent")
        self.assertEqual(out[0]["cues"], [0, 1])

    def test_cozx_new_narration_with_other_sentences_spreads_the_cues(self):
        scenes = [scene("bullets", lines=["a", "b"], cues=[0, 0])]
        op = UpdateScene(op="update", sceneId="s1", narration="Một. Hai.")
        out, _ = apply_ops(scenes, [op], "agent")
        self.assertEqual(out[0]["cues"], [0, 1])

    def test_cozx_narration_as_one_block_puts_each_line_on_the_sentence_that_says_it(self):
        scenes = [scene("bullets", lines=["Mở bảng", "Lọc ngày", "Sắp xếp"], cues=[0, 1, 2])]
        op = UpdateScene(op="update", sceneId="s1", narration="Bắt đầu nào. Ta mở bảng. Rồi lọc theo ngày. Cuối cùng sắp xếp.")
        out, _ = apply_ops(scenes, [op], "agent")
        self.assertEqual(out[0]["cues"], [1, 2, 3])

    def test_cozx_beats_become_lines_narration_and_cues(self):
        from app.capabilities.instructor.lesson_author import _from_beats

        beats = {"intro": "Ba bước.", "points": [{"line": "Mở bảng", "say": "Ta mở bảng."},
                                                 {"line": "Lọc ngày", "say": "Rồi lọc theo ngày."}]}
        ops, wording = _from_beats([{"op": "update", "sceneId": "s1", "beats": beats},
                                    {"op": "insert", "index": 1, "scene": {"kind": "takeaway", "heading": "Nhớ",
                                                                           "beats": {"points": [{"line": "Lọc trước", "say": "Sắp xếp."}]}}}],
                                   {"s1": "bullets"})
        self.assertEqual((ops[0]["lines"], ops[0]["cues"], ops[0]["narration"]),
                         (["Mở bảng", "Lọc ngày"], [1, 2], "Ba bước. Ta mở bảng. Rồi lọc theo ngày."))
        self.assertNotIn("beats", ops[0])
        self.assertEqual(ops[1]["scene"]["lines"], ["Lọc trước"])
        self.assertEqual(len(wording), 1)
        out, _ = apply_ops([scene("bullets", lines=["a"], cues=[0])], [UpdateScene.model_validate(ops[0])], "agent")
        self.assertEqual(out[0]["cues"], [1, 2])

    def test_a_layout_the_author_asks_for_is_marked_and_no_pass_touches_the_others(self):
        scenes = [scene("bullets", sid=f"s{i}", lines=["a"], cues=[0]) for i in range(3)]
        op = UpdateScene(op="update", sceneId="s0", layout="spotlight")
        out, _ = apply_ops(scenes, [op], "agent")
        self.assertEqual((out[0]["layout"], out[0]["layoutBy"]), ("spotlight", "author"))
        # slots make a relayout unnecessary: the other scenes keep what they had
        self.assertEqual([s.get("layout") for s in out[1:]], [None, None])
        for pick in ("slot-3", "x-b2"):
            out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", layout=pick)], "agent")
            self.assertEqual((out[1]["layout"], out[1]["layoutBy"]), (pick, "author"))

    def test_a_slot_beyond_six_is_a_bad_op(self):
        with self.assertRaises(ProblemDetailException):
            apply_ops([scene("bullets", lines=["a"], cues=[0])], [UpdateScene(op="update", sceneId="s1", layout="slot-7")],
                      "agent")

    def test_a_layout_of_another_kind_is_a_bad_op_and_a_kind_switch_resets_the_layout(self):
        scenes = [scene("bullets", lines=["a"], cues=[0], layout="spotlight", layoutBy="author")]
        with self.assertRaises(ProblemDetailException) as raised:
            apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", layout="wide")], "agent")
        self.assertEqual(raised.exception.status, 400)
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", kind="takeaway")], "agent")
        self.assertEqual((out[0]["layoutBy"], out[0]["layout"]), (None, None))

    def test_explicit_cues_that_do_not_fit_are_refused(self):
        scenes = [scene("bullets", lines=["a"], cues=[0])]
        with self.assertRaises(ProblemDetailException):
            apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", cues=[9])], "instructor")

    def test_editing_the_code_keeps_the_steps_that_fit_and_cozx_rewrites_them(self):
        steps = [{"action": "type", "line": i, "cue": min(i, 2)} for i in range(4)]
        scenes = [scene("code", lines=["x"], cues=[0], steps=steps)]
        short = "SELECT 1\nFROM t"
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", code=short)], "instructor")
        self.assertEqual([s["line"] for s in out[0]["steps"]], [0, 1])
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", code="a\nb\nc")], "agent")
        self.assertEqual([(s["action"], s["line"]) for s in out[0]["steps"]], [("type", 0), ("type", 1), ("type", 2)])
        out, _ = apply_ops(scenes, [UpdateScene(op="update", sceneId="s1", kind="bullets", lines=["a"])], "agent")
        self.assertIsNone(out[0]["steps"])

    def test_an_inserted_scene_gets_cues_steps_and_a_layout(self):
        from app.lesson_drafts.schemas import InsertScene

        content = SceneContent.model_validate({"kind": "code", "heading": "Mới", "lines": ["Chú ý"], "code": CODE,
                                               "narration": NARRATION})
        out, touched = apply_ops([scene("title", lines=["a"])], [InsertScene(op="insert", index=1, scene=content,
                                                                             sceneId="n1")], "agent")
        inserted = out[1]
        self.assertEqual((inserted["cues"], len(inserted["steps"]), inserted["layout"]), ([0], 4, None))
        self.assertEqual(touched, ["n1"])
