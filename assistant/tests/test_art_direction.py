"""CozX's art direction for a course (spec ai-lesson-styles, UC-AIS-10, BR-AIS-33..37): the check of the wider vocabulary
(glyph, motif, pattern, emphasis), the idea and motif writers, and the `design_course_art` tool against a mocked learning."""

import copy
import json
import unittest
from unittest.mock import patch

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

import httpx
from pydantic_ai import RunUsage

from app.lesson_drafts.art_direction import design_art_direction, draw_motif, idea_prompt
from app.lesson_drafts.layout_check import check_layout_set, check_variant
from app.lesson_drafts.layout_writer import design_prompt, design_set, page_prompt, revise_prompt
from app.tools.http import ServiceClient
from tests.test_lesson_layouts import answer, at, reference, region_of, scripted, variant_of, STYLE
from tests.test_lesson_style_tools import CHECK_URL, KIT_URL, STYLE_URL, DEFAULT, StyleLearning, StyleToolsBase, ok


PALETTE = {"bg": "#F6F8F5", "ink": "#14201A", "muted": "#56655C", "brand": "#1F7A4D", "deep": "#0F3D27",
           "soft": "#D7EEDF", "accent": "#E8A33D", "accentInk": "#241500", "surface": "#FFFFFF", "line": "#D5DED8",
           "codeBg": "#12251B", "keyword": "#7EE2A8", "string": "#F6C76B", "number": "#F49B8B"}
CONCEPT = "Bảng tính: lưới ô mờ, ô đang chọn là màu nhấn"
PARTS = {"frame": "ledger", "code": "numbered", "card": "outline", "list": "rows", "heading": "kicker"}


def idea(**fields) -> dict:
    return {"concept": CONCEPT, "type": "Số lớn như số hàng; tiêu đề nhỏ như tên cột", "colour": "Một khối đậm mỗi trang",
            "avoid": ["Thẻ bo tròn", "Bóng đổ"], "motifIdea": "một ô đang được chọn", "palette": PALETTE,
            "font": "noto-sans", "backdrop": "grid", "components": PARTS, **fields}


def drawing(nodes: int = 1) -> dict:
    return {"idea": "ô đang chọn", "nodes": [{"shape": "rect", "x": 10, "y": 10, "width": 80, "height": 80,
                                              "stroke": "accent", "strokeWidth": 3} for _ in range(nodes)]}


def sheet() -> dict:
    return answer(reference("sheet"))


class VocabularyRulesTest(unittest.TestCase):
    """The new decor shapes and the emphasis, on the editorial reference set's first bullets page."""

    def setUp(self):
        self.set = reference("editorial")

    def check(self, mutate, **kwargs):
        broken = copy.deepcopy(self.set)
        mutate(broken)
        return check_layout_set(broken, **kwargs)

    @staticmethod
    def decor(*shapes):
        def mutate(s):
            variant_of(s, "bullets", 0)["decor"] = list(shapes)
        return mutate

    def test_the_reference_sets_with_the_new_vocabulary_pass_untouched(self):
        for name in ("sheet", "magazine"):
            found = check_layout_set(reference(name))
            self.assertEqual((found.problems, found.clamped), ([], []), name)

    def test_a_glyph_without_its_data_and_a_literal_without_text_are_dropped_as_clamped(self):
        bare = {"shape": "glyph", "at": at(20, 1, 5, 4), "fill": "line", "opacity": 0.1}
        literal = {**bare, "glyph": {"source": "literal"}}
        found = self.check(self.decor(bare, literal))
        self.assertEqual(found.problems, [])
        self.assertEqual(len([c for c in found.clamped if "glyph" in c]), 2)
        self.assertEqual(variant_of(found.layout_set, "bullets", 0)["decor"], [])

    def test_a_glyph_with_data_is_kept_and_a_literal_is_at_most_three_characters(self):
        good = {"shape": "glyph", "at": at(20, 1, 5, 4), "fill": "line", "opacity": 0.1, "glyph": {"source": "sceneNumber"}}
        found = self.check(self.decor(good))
        self.assertEqual((found.problems, found.clamped), ([], []))
        self.assertEqual(variant_of(found.layout_set, "bullets", 0)["decor"][0]["glyph"], {"source": "sceneNumber"})
        long = {**good, "glyph": {"source": "literal", "text": "abcd"}}
        self.assertTrue(self.check(self.decor(long)).problems)

    def test_a_pattern_goes_on_a_rect_a_band_or_a_polygon_only(self):
        def patterned(shape, **extra):
            return {"shape": shape, "at": at(1, 8, 24, 4), "fill": "line", "opacity": 0.2,
                    "pattern": {"kind": "grid", "scale": 2}, **extra}

        for shape, extra in (("rect", {}), ("band", {}), ("polygon", {"points": "0,0 100,0 100,100 0,100"})):
            found = self.check(self.decor(patterned(shape, **extra)))
            self.assertEqual((found.problems, found.clamped), ([], []), shape)
        found = self.check(self.decor(patterned("circle")))
        self.assertEqual(found.problems, [])
        self.assertTrue(any("circle cannot have a pattern" in c for c in found.clamped), found.clamped)
        self.assertEqual(variant_of(found.layout_set, "bullets", 0)["decor"], [])
        self.assertTrue(self.check(self.decor({**patterned("rect"), "pattern": {"kind": "grid", "scale": 5}})).problems)

    def test_more_glyphs_or_motifs_on_a_page_than_the_metrics_allow_is_a_problem(self):
        glyph = {"shape": "glyph", "at": at(20, 1, 5, 4), "fill": "line", "opacity": 0.1, "glyph": {"source": "headingWord"}}
        motif = {"shape": "motif", "at": at(2, 8, 4, 4)}
        found = self.check(self.decor(glyph, glyph))
        self.assertTrue(any("2 glyph decor shapes; at most 1 per page" in p for p in found.problems), found.problems)
        self.assertEqual(self.check(self.decor(motif, motif)).problems, [])
        found = self.check(self.decor(motif, motif, motif))
        self.assertTrue(any("3 motif decor shapes; at most 2 per page" in p for p in found.problems), found.problems)

    def test_one_region_per_page_carries_an_emphasis(self):
        def marked(*roles):
            def mutate(s):
                for role in roles:
                    region_of(variant_of(s, "bullets", 0), role)["emphasis"] = "frame"
            return mutate

        self.assertEqual(self.check(marked("heading")).problems, [])
        found = self.check(marked("heading", "lines"))
        self.assertTrue(any("2 regions have an emphasis" in p for p in found.problems), found.problems)
        self.assertTrue(self.check(lambda s: region_of(variant_of(s, "bullets", 0), "lines").update(emphasis="glow")).problems)

    def test_text_over_a_strong_glyph_or_pattern_needs_a_surface_but_a_faint_one_is_a_texture(self):
        def glyph(opacity, fill="brand"):
            return {"shape": "glyph", "at": at(1, 1, 8, 6), "fill": fill, "opacity": opacity, "glyph": {"source": "sceneNumber"}}

        def pattern(opacity, fill="accent"):
            return {"shape": "rect", "at": at(1, 1, 8, 6), "fill": fill, "opacity": opacity, "pattern": {"kind": "dots"}}

        for strong in (glyph(0.9), pattern(0.9)):
            found = self.check(self.decor(strong))
            self.assertTrue(any("text over decor needs a surface" in p for p in found.problems), found.problems)
        for texture in (glyph(0.15), pattern(0.2), glyph(0.9, "soft"), pattern(0.9, "line")):
            self.assertEqual(self.check(self.decor(texture)).problems, [])

        def carded(s):
            variant = variant_of(s, "bullets", 0)
            variant["decor"] = [glyph(0.9)]
            region_of(variant, "heading")["surface"] = "card"
        self.assertEqual(self.check(carded).problems, [])

    def test_text_over_a_motif_needs_a_surface_unless_the_motif_is_faint(self):
        def on_heading(opacity=None, surface=None):
            def mutate(s):
                variant = variant_of(s, "bullets", 0)
                heading = region_of(variant, "heading")
                c = heading["at"]
                motif = {"shape": "motif", "at": at(c["col"], c["row"], 2, min(2, c["rowSpan"]))}
                if opacity is not None:
                    motif["opacity"] = opacity
                variant["decor"] = [motif]
                if surface:
                    heading["surface"] = surface
            return mutate

        found = self.check(on_heading())
        self.assertTrue(any("sits over the motif" in p for p in found.problems), found.problems)
        self.assertEqual(self.check(on_heading(opacity=0.2)).problems, [])
        self.assertEqual(self.check(on_heading(surface="card")).problems, [])

    def test_a_motif_needs_no_fill_and_any_other_shape_without_one_takes_the_accent(self):
        motif = {"shape": "motif", "at": at(2, 8, 4, 4)}
        self.assertEqual(self.check(self.decor(motif)).problems, [])
        found = self.check(self.decor({"shape": "rect", "at": at(20, 8, 4, 4)}))
        self.assertTrue(any("had no fill: given the accent" in c for c in found.clamped), found.clamped)

    def test_a_motif_decor_is_dropped_as_clamped_when_the_course_has_no_motif_and_kept_otherwise(self):
        motif = {"shape": "motif", "at": at(2, 8, 4, 4)}
        for has_motif in (None, True):
            found = self.check(self.decor(motif), has_motif=has_motif)
            self.assertEqual((found.problems, found.clamped), ([], []))
            self.assertEqual(len(variant_of(found.layout_set, "bullets", 0)["decor"]), 1)
        found = self.check(self.decor(motif), has_motif=False)
        self.assertEqual(found.problems, [])
        self.assertTrue(any("the course has no motif" in c for c in found.clamped), found.clamped)
        self.assertEqual(variant_of(found.layout_set, "bullets", 0)["decor"], [])

    def test_a_page_of_its_own_is_checked_with_the_same_vocabulary(self):
        page = copy.deepcopy(variant_of(self.set, "bullets", 0))
        page["decor"] = [{"shape": "motif", "at": at(2, 8, 4, 4)}]
        self.assertEqual(check_variant("bullets", page, fit=False).problems, [])
        found = check_variant("bullets", page, fit=False, has_motif=False)
        self.assertEqual(found.layout_set["decor"], [])


class WritersTest(unittest.IsolatedAsyncioTestCase):
    async def idea(self, answers, **kwargs):
        model, prompts = scripted(list(answers))
        result = await design_art_direction("Cơ sở dữ liệu", "như bảng tính", STYLE, None, model, RunUsage(), **kwargs)
        return result, prompts

    async def test_the_idea_is_asked_with_the_guide_the_course_and_the_request(self):
        result, prompts = await self.idea([idea()])
        self.assertEqual((result.attempts, result.problems), (1, []))
        for expected in ("A course has one art direction", "Cơ sở dữ liệu", "như bảng tính", "font jakarta",
                         "jakarta, bevietnam, noto-sans, noto-serif"):
            self.assertIn(expected, prompts[0])
        stored = result.draft.stored()
        self.assertEqual(stored["concept"], CONCEPT)
        self.assertEqual(stored["avoid"], ["Thẻ bo tròn", "Bóng đổ"])
        self.assertNotIn("motif", stored)
        self.assertEqual(result.draft.colours()["brand"], "#1F7A4D")

    async def test_the_brand_colour_is_told_and_wins_over_what_the_model_wrote(self):
        result, prompts = await self.idea([idea()], brand="#aa3300")
        self.assertIn("#AA3300", prompts[0])
        self.assertEqual(result.draft.colours()["brand"], "#AA3300")

    async def test_a_current_concept_is_given_to_move_away_from(self):
        _, prompts = await self.idea([idea()], avoid_concept="Một nhành cây")
        self.assertIn("Một nhành cây", prompts[0])
        self.assertIn("different picture", prompts[0])
        self.assertNotIn("Một nhành cây", idea_prompt("x", "", STYLE, None))

    async def test_a_reply_out_of_shape_or_failing_the_palette_check_is_sent_back_once(self):
        result, prompts = await self.idea(["not json", idea()])
        self.assertEqual((result.attempts, result.problems), (2, []))
        self.assertIn("did not fit the shape", prompts[1])
        # one avoid line is not enough: two to three
        result, _ = await self.idea([idea(avoid=["a"]), idea()])
        self.assertEqual(result.attempts, 2)

        async def verify(draft):
            return ["bg and ink: contrast 2.1"]

        result, prompts = await self.idea([idea(), idea()], verify=verify)
        self.assertIsNone(result.draft)
        self.assertEqual((result.attempts, result.problems), (2, ["bg and ink: contrast 2.1"]))
        self.assertIn("contrast 2.1", prompts[1])

    async def test_the_motif_is_drawn_within_its_node_limit_and_dropped_after_two_tries(self):
        model, prompts = scripted([drawing(60)])
        found, problems = await draw_motif(CONCEPT, "một ô", model, RunUsage())
        self.assertEqual((len(found["nodes"]), problems), (60, []))
        self.assertIn("at most 60 nodes", prompts[0])
        self.assertIn(CONCEPT, prompts[0])
        model, prompts = scripted([drawing(61), drawing(61)])
        found, problems = await draw_motif(CONCEPT, "một ô", model, RunUsage())
        self.assertIsNone(found)
        self.assertIn("61 nodes; at most 60", problems[0])
        self.assertIn("rejected", prompts[1])

    async def test_a_set_made_for_an_art_direction_leads_with_it_and_drops_a_motif_the_course_lacks(self):
        art = {"concept": CONCEPT, "type": "Số lớn", "colour": "Một khối đậm", "avoid": ["Bóng đổ", "Thẻ"]}
        prompt = design_prompt("x", "y", STYLE, None, art_direction=art)
        self.assertTrue(prompt.startswith("ART DIRECTION"))
        self.assertIn(CONCEPT, prompt)
        self.assertIn("no motif", prompt)
        self.assertIn("at least half", prompt)
        with_motif = design_prompt("x", "y", STYLE, None, art_direction={**art, "motif": drawing()})
        self.assertIn("a decor `motif`", with_motif)
        self.assertNotIn("ART DIRECTION", design_prompt("x", "y", STYLE, None))
        # the sheet reference set uses the motif: without one it is still accepted, the motif decor clamped away
        model, _ = scripted([sheet()])
        designed = await design_set("", "x", STYLE, None, model, RunUsage(), art_direction=art)
        self.assertIsNotNone(designed.layout_set)
        self.assertTrue(any("the course has no motif" in c for c in designed.clamped))
        self.assertFalse(any(d["shape"] == "motif" for vs in designed.layout_set["variants"].values()
                             for v in vs for d in v.get("decor") or []))
        model, _ = scripted([sheet()])
        designed = await design_set("", "x", STYLE, None, model, RunUsage(), art_direction={**art, "motif": drawing()})
        self.assertEqual(designed.clamped, [])
        self.assertTrue(any(d["shape"] == "motif" for vs in designed.layout_set["variants"].values()
                            for v in vs for d in v.get("decor") or []))


class BrandLearning(StyleLearning):
    def __call__(self, request):
        if request.url.path == KIT_URL:
            return ok({"displayName": "Sao Mai", "brandColor": "#AA3300", "accentColor": "#00AA33", "templates": [],
                       "assets": {}})
        return super().__call__(request)


class RefusingPalette(StyleLearning):
    """Learning's check refusing every palette."""

    def __call__(self, request):
        if request.url.path == CHECK_URL:
            self.calls.append((request.method, request.url.path, json.loads(request.content), None))
            return httpx.Response(400, json={"code": "VALIDATION_FAILED", "detail": "palette: ink on bg is 2.1:1"})
        return super().__call__(request)


class FollowsTheCourseIdeaTest(unittest.TestCase):
    def test_a_scene_page_and_a_redone_variant_are_told_the_course_idea(self):
        style = {**STYLE, "artDirection": {"concept": "Một bảng tính", "motif": {"idea": "ô chọn", "nodes": [["rect", {"x": 1, "y": 1, "width": 9, "height": 9, "fill": "brand"}]]}}}
        scene = {"kind": "bullets", "heading": "H", "lines": ["a", "b"]}
        self.assertIn("ART DIRECTION", page_prompt(scene, "x", "SQL", style))
        current = reference("cards")
        variant = variant_of(current, "bullets")
        self.assertIn("Một bảng tính", revise_prompt("bullets", variant, current, "SQL", "x", style, None))
        self.assertNotIn("ART DIRECTION", page_prompt(scene, "x", "SQL", STYLE))


class ArtToolTest(StyleToolsBase):
    async def design(self, steps, tool="design_course_art", args=None, **turn):
        model, prompts = scripted(list(steps))
        self.prompts = prompts
        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=model):
            return await self.turn([(tool, args if args is not None else {"request": "như bảng tính"}), "Xong."], **turn)

    def use(self, learning):
        self.learning = learning
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(learning))

    def puts(self):
        return [c for c in self.learning.calls if c[0] == "PUT"]

    async def test_the_idea_the_motif_and_the_set_are_saved_as_one_new_style_with_a_card(self):
        _, events, seen = await self.design([idea(), drawing(), sheet()])
        self.assertEqual(len(self.prompts), 3)
        self.assertTrue(self.prompts[2].startswith("ART DIRECTION"))
        [put] = self.puts()
        self.assertEqual((put[2]["source"], put[3]), ("COZX", "Bearer exchanged:token-e1"))
        spec = put[2]["spec"]
        self.assertEqual(spec["palette"], PALETTE)
        self.assertEqual(spec["font"], "noto-sans")
        self.assertEqual(spec["artDirection"]["concept"], CONCEPT)
        self.assertEqual(spec["artDirection"]["motif"]["idea"], "ô đang chọn")
        self.assertEqual(spec["layoutSet"]["name"], "Bảng tính")
        self.assertNotIn("motifIdea", spec["artDirection"])
        [card] = self.named(events, "style_changed")
        self.assertEqual((card["kind"], card["concept"]), ("artDirection", CONCEPT))
        self.assertNotIn("artDirection", card["before"])
        self.assertNotEqual(card["before"]["palette"], card["after"]["palette"])
        self.assertEqual(card["after"]["artDirection"]["concept"], CONCEPT)
        self.assertEqual(self.learning.version, 1)
        self.assertIn(CONCEPT, self.told(seen))

    async def test_the_palette_is_checked_with_the_whole_style_before_anything_is_drawn(self):
        await self.design([idea(), drawing(), sheet()])
        checks = [c for c in self.learning.calls if c[1] == CHECK_URL]
        self.assertEqual(len(checks), 2)
        self.assertEqual(checks[0][2]["spec"]["palette"], PALETTE)
        self.assertNotIn("layoutSet", checks[0][2]["spec"])
        self.assertIn("layoutSet", checks[1][2]["spec"])
        order = [c[0] + c[1] for c in self.learning.calls if c[0] == "PUT" or c[1] == CHECK_URL]
        self.assertEqual(order, ["POST" + CHECK_URL, "POST" + CHECK_URL, "PUT" + STYLE_URL])

    async def test_a_courses_layouts_without_an_art_direction_are_made_with_one_first_and_the_tool_says_so(self):
        _, events, seen = await self.design([idea(), drawing(), sheet()], tool="design_course_layouts",
                                            args={"request": "gọn"})
        self.assertEqual(len(self.puts()), 1)
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "artDirection")
        self.assertIn("no art direction yet", self.told(seen))

    async def test_a_course_with_an_art_direction_gets_layouts_that_follow_it_and_no_new_idea(self):
        self.learning.style = {**DEFAULT, "artDirection": {"concept": CONCEPT, "motif": drawing()}}
        _, events, _ = await self.design([sheet()], tool="design_course_layouts", args={"request": "gọn"})
        self.assertEqual(len(self.prompts), 1)
        self.assertTrue(self.prompts[0].startswith("ART DIRECTION"))
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "layouts")
        self.assertEqual(card["after"]["artDirection"]["concept"], CONCEPT)

    # TC-AIS-12-02
    async def test_the_brand_colour_of_the_kit_is_pinned_in_the_palette(self):
        self.use(BrandLearning())
        await self.design([idea(), drawing(), sheet()])
        self.assertIn("#AA3300", self.prompts[0])
        [put] = self.puts()
        self.assertEqual(put[2]["spec"]["palette"]["brand"], "#AA3300")
        # the logo of the course stays as it was
        self.assertEqual(put[2]["spec"]["logo"], DEFAULT["logo"])

    async def test_another_idea_is_asked_with_the_current_one_to_move_away_from(self):
        self.learning.style = {**DEFAULT, "artDirection": {"concept": "Một nhành cây", "motif": drawing()}}
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, _ = await self.design([idea(), drawing(), sheet()], args={"request": "", "different": True})
        self.assertIn("Một nhành cây", self.prompts[0])
        self.assertEqual(self.named(events, "style_changed")[0]["before"]["artDirection"]["concept"], "Một nhành cây")
        # without `different` the current concept is not mentioned
        self.learning.style = {**DEFAULT, "artDirection": {"concept": "Một nhành cây"}}
        await self.design([idea(), drawing(), sheet()], key="k2", args={"request": ""})
        self.assertNotIn("Một nhành cây", self.prompts[0])

    # TC-AISR-12-04
    async def test_a_motif_that_fails_twice_is_left_out_and_the_pages_use_glyphs_and_patterns(self):
        _, events, seen = await self.design([idea(), drawing(61), drawing(61), sheet()])
        [put] = self.puts()
        self.assertNotIn("motif", put[2]["spec"]["artDirection"])
        self.assertIn("no motif", self.prompts[-1])
        set_decor = [d["shape"] for vs in put[2]["spec"]["layoutSet"]["variants"].values() for v in vs
                     for d in v.get("decor") or []]
        self.assertNotIn("motif", set_decor)
        self.assertIn("motif could not be drawn", self.told(seen))
        self.assertEqual(len(self.named(events, "style_changed")), 1)

    async def test_a_palette_learning_refuses_twice_saves_nothing_and_draws_nothing(self):
        self.use(RefusingPalette())
        _, events, seen = await self.design([idea(), idea()])
        self.assertEqual((self.puts(), self.named(events, "style_changed")), ([], []))
        self.assertEqual(len(self.prompts), 2)
        self.assertIn("ink on bg is 2.1:1", self.prompts[1])
        note = self.told(seen)
        self.assertIn("nothing was saved", note)
        self.assertIn("ink on bg", note)

    async def test_a_set_that_never_passes_saves_nothing_even_though_the_idea_did(self):
        broken = copy.deepcopy(reference("sheet"))
        region_of(variant_of(broken, "bullets"), "lines")["at"]["row"] = 1
        _, events, seen = await self.design([idea(), drawing(), *[answer(broken)] * 3])
        self.assertEqual((self.puts(), self.named(events, "style_changed")), ([], []))
        note = self.told(seen)
        self.assertIn("nothing was saved", note)
        self.assertIn("overlap", note)

    # TC-AIS-12-04
    async def test_a_template_course_a_refused_caller_and_a_refused_save_get_the_plain_answers(self):
        self.learning.source, self.learning.version = "TEMPLATE", 2
        _, events, seen = await self.design([idea()])
        self.assertEqual((self.named(events, "style_changed"), self.prompts), ([], []))
        self.assertIn("PowerPoint template", self.told(seen))
        self.learning.source, self.learning.version, self.learning.put_status = "COZX", 1, 403
        _, events, seen = await self.design([idea(), drawing(), sheet()], key="k2")
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager", self.told(seen))
        self.learning.forbid = True
        _, _, seen = await self.design([], key="k3")
        self.assertEqual(self.prompts, [])
        self.assertIn("Only the course owner or a manager", self.told(seen))


class InstructionsTest(unittest.TestCase):
    def test_the_capability_offers_the_tool_and_says_when_to_use_it(self):
        from app.agent.registry import registry

        capability = registry.get("instructor.lesson_author")
        self.assertIn("design_course_art", capability.toolset.tools)
        from app.capabilities.instructor.lesson_author import LOOK_INSTRUCTIONS as text
        for expected in ("design_course_art", "different true", "brand colour", "no art direction yet"):
            self.assertIn(expected.lower(), text.lower())


if __name__ == "__main__":
    unittest.main()
