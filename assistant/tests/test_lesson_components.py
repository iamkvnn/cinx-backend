"""CozX and the component styles (spec ai-lesson-styles, UC-AIS-11, BR-AIS-38..42): the ids the art direction may pick are
the library's, the idea stores them with the backdrop, `update_course_style` patches them with a card and an undo, and the
layout check fits text to the room a heading, code or list style takes."""

import copy
import json
import unittest

import httpx
from typing import get_args
from unittest.mock import patch

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from pydantic_ai import RunUsage

from app.capabilities.instructor.lesson_author import ComponentChanges, StyleChanges
from app.lesson_drafts import style_presets as catalogue
from app.lesson_drafts.art_direction import (COMPONENT_PARTS, MAX_OTHER_COURSES, used_text, ArtDirectionDraft, ComponentStyles, component_ids,
                                             components_text, design_art_direction, idea_prompt)
from app.lesson_drafts.contract import contract_dir, load_json
from app.tools.http import ServiceClient
from app.lesson_drafts.layout_check import check_layout_set, check_variant, code_room, room_of
from tests.test_art_direction import CONCEPT, PARTS, drawing, idea, scripted, sheet
from tests.test_lesson_layouts import STYLE, reference, region_of, variant_of
from tests.test_lesson_style_tools import StyleToolsBase


LIBRARY = json.loads((contract_dir() / "components.json").read_text(encoding="utf-8"))
ART = {"concept": CONCEPT, "type": "Số lớn", "colour": "Một khối đậm", "avoid": ["Bóng đổ", "Thẻ"],
       "components": {"frame": "classic", "code": "card", "card": "soft", "list": "plain", "heading": "plain"}}


def ids(part: str) -> list[str]:
    return [style["id"] for style in LIBRARY[part]["styles"]]


class LibraryTest(unittest.TestCase):
    def test_the_ids_the_model_may_pick_are_the_libraries_ids(self):
        fields = ComponentStyles.model_fields
        self.assertEqual(set(fields), set(COMPONENT_PARTS))
        for part in COMPONENT_PARTS:
            with self.subTest(part=part):
                self.assertEqual(list(get_args(fields[part].annotation)), ids(part))
                self.assertEqual(list(component_ids(part)), ids(part))
        # the backdrop is the style's own field and the library's background
        self.assertEqual(set(get_args(ArtDirectionDraft.model_fields["backdrop"].annotation)), set(ids("background")))
        self.assertEqual(set(catalogue.BACKDROPS), set(ids("background")))

    def test_the_reply_schema_lists_the_ids_and_needs_every_part(self):
        schema = ArtDirectionDraft.model_json_schema()
        parts = schema["$defs"]["ComponentStyles"]
        for part in COMPONENT_PARTS:
            self.assertEqual(parts["properties"][part]["enum"], ids(part))
        self.assertEqual(set(parts["required"]), set(COMPONENT_PARTS))
        self.assertIn("components", schema["required"])
        self.assertIn("backdrop", schema["required"])
        self.assertIn("paper", schema["properties"]["backdrop"]["enum"])

    def test_a_part_style_outside_the_library_is_refused_by_the_shape(self):
        with self.assertRaises(ValueError):
            ComponentStyles.model_validate({**PARTS, "code": "neon"})
        with self.assertRaises(ValueError):
            ComponentChanges.model_validate({"background": "paper"})

    def test_the_text_for_the_model_gives_each_style_and_what_a_frame_does_with_progress(self):
        text = components_text()
        for part in ("background", *COMPONENT_PARTS):
            for style_id in ids(part):
                self.assertIn(f"- {style_id}:", text)
        self.assertIn("minimal:", text)
        self.assertIn("[progress: none]", text)
        self.assertNotIn("background:", components_text(with_background=False))
        self.assertIn("progress is none (minimal)", ComponentChanges.model_json_schema()["properties"]["frame"]["description"])

    def test_every_style_says_what_it_fits_and_the_order_is_fixed_per_course_but_differs_between_courses(self):
        for part in ("background", *COMPONENT_PARTS):
            self.assertTrue(all(s.get("fits") for s in load_json("components.json")[part]["styles"]), part)
        text = components_text(shuffle="course-a")
        self.assertIn("Fits: shell, devops", text)
        self.assertEqual(text, components_text(shuffle="course-a"))
        orders = {components_text(shuffle=f"course-{i}") for i in range(6)}
        self.assertGreater(len(orders), 1)
        # unshuffled, the library's own order
        self.assertLess(components_text().index("- classic:"), components_text().index("- ledger:"))

    def test_the_other_courses_parts_are_listed_for_the_model_to_keep_away_from(self):
        self.assertEqual(used_text(None), "")
        self.assertEqual(used_text([{"background": None}]), "")
        text = used_text([{"background": "paper", "frame": "ledger", "list": "rows"}] * 9)
        self.assertIn("- background paper, frame ledger, list rows", text)
        self.assertEqual(text.count("\n- "), MAX_OTHER_COURSES)
        prompt = idea_prompt("Git", "", STYLE, None, seed="c1", used=[{"frame": "ledger"}])
        self.assertIn("other courses already use", prompt)
        self.assertIn("- frame ledger", prompt)


class DraftTest(unittest.IsolatedAsyncioTestCase):
    def test_the_draft_stores_its_components_and_leaves_the_backdrop_to_the_style(self):
        draft = ArtDirectionDraft.model_validate(idea())
        stored = draft.stored()
        self.assertEqual(stored["components"], PARTS)
        self.assertNotIn("backdrop", stored)
        self.assertEqual(draft.backdrop, "grid")
        # a copy: changing the stored art direction never changes the draft
        stored["components"]["code"] = "slab"
        self.assertEqual(draft.stored()["components"]["code"], "numbered")

    async def test_the_idea_is_asked_with_the_components_part_of_the_guide_and_the_library(self):
        model, prompts = scripted([idea()])
        result = await design_art_direction("Git", "như một trang in", STYLE, None, model, RunUsage())
        self.assertEqual(result.draft.components.model_dump(), PARTS)
        for expected in ("COMPONENTS AND THE FRAME", "Read each style's `fits`", "terminal: A terminal window", "paper: Warm paper",
                         "[progress: none]", "default classic"):
            self.assertIn(expected, prompts[0])
        self.assertIn("COMPONENTS AND THE FRAME", idea_prompt("x", "", STYLE, None))

    async def test_a_reply_without_the_parts_or_with_a_wrong_id_is_sent_back_once(self):
        bare = {k: v for k, v in idea().items() if k not in ("components", "backdrop")}
        model, prompts = scripted([bare, idea(components={**PARTS, "frame": "sidebar"}), idea()])
        result = await design_art_direction("Git", "", STYLE, None, model, RunUsage())
        self.assertIsNone(result.draft)
        self.assertEqual(result.attempts, 2)
        self.assertIn("did not fit the shape", prompts[1])


class ArtComponentsToolTest(StyleToolsBase):
    async def design(self, steps, tool="design_course_art", args=None, **turn):
        model, prompts = scripted(list(steps))
        self.prompts = prompts
        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=model):
            return await self.turn([(tool, args if args is not None else {"request": "như bảng tính"}), "Xong."], **turn)

    def puts(self):
        return [c for c in self.learning.calls if c[0] == "PUT"]

    async def test_the_idea_saves_its_parts_in_the_art_direction_and_its_backdrop_in_the_style(self):
        _, events, _ = await self.design([idea(), drawing(), sheet()])
        [put] = self.puts()
        spec = put[2]["spec"]
        self.assertEqual(spec["backdrop"], "grid")
        self.assertEqual(spec["artDirection"]["components"], PARTS)
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "artDirection")
        self.assertEqual(card["before"]["backdrop"], "dots")
        self.assertEqual((card["after"]["backdrop"], card["after"]["artDirection"]["components"]), ("grid", PARTS))

    async def test_another_idea_picks_the_parts_again(self):
        await self.design([idea(), drawing(), sheet()])
        other = {"frame": "minimal", "code": "terminal", "card": "flat", "list": "check", "heading": "bar"}
        _, events, _ = await self.design([idea(concept="Một cửa sổ dòng lệnh", components=other, backdrop="none"),
                                          drawing(), sheet()], args={"request": "", "different": True})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["after"]["artDirection"]["components"], other)
        self.assertEqual(card["after"]["backdrop"], "none")
        self.assertEqual(card["before"]["artDirection"]["components"], PARTS)
        self.assertIn(CONCEPT, self.prompts[0])

    async def test_the_idea_is_kept_apart_from_the_parts_of_the_instructors_other_courses(self):
        from tests.test_lesson_style_tools import DEFAULT, StyleLearning, ok

        class Others(StyleLearning):
            def __call__(self, request):
                if request.url.path == "/api/v1/learning/instructor/courses":
                    self.listed = dict(request.url.params)
                    return httpx.Response(200, json={"success": True, "data": [{"id": "c1"}, {"id": "c9"}, {"id": "c8"}],
                                                     "meta": {}})
                if request.url.path == "/api/v1/learning/instructor/courses/c9/lesson-style":
                    other = {**DEFAULT, "backdrop": "paper",
                             "artDirection": {"concept": "Bản in", "components": {"frame": "ledger", "list": "rows"}}}
                    return ok({"style": other, "version": 3, "source": "COZX"})
                if request.url.path == "/api/v1/learning/instructor/courses/c8/lesson-style":
                    return httpx.Response(403, json={"code": "FORBIDDEN", "detail": "no"})
                return super().__call__(request)

        self.learning = Others()
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(self.learning))
        await self.design([idea(), drawing(), sheet()])
        self.assertEqual(self.learning.listed["role"], "OWNER")
        self.assertIn("- background paper, frame ledger, list rows", self.prompts[0])
        # the course itself is never one of the others
        self.assertEqual(self.prompts[0].count("\n- background"), 1)

    async def test_the_layout_set_is_designed_with_the_parts_in_its_art_direction(self):
        await self.design([idea(), drawing(), sheet()])
        self.assertIn("ART DIRECTION", self.prompts[2])


ARTFUL = {"concept": CONCEPT, "components": {**PARTS}}


class ComponentsPatchTest(StyleToolsBase):
    async def prime(self, **style):
        from tests.test_lesson_style_tools import DEFAULT

        self.learning.style, self.learning.version, self.learning.source = {**DEFAULT, **style}, 1, "COZX"

    async def change(self, changes, user=None):
        return await self.turn([("update_course_style", {"changes": changes}), "Xong."], user=user)

    def puts(self):
        return [c for c in self.learning.calls if c[0] == "PUT"]

    async def test_a_patch_changes_only_the_parts_it_names_and_the_card_says_components(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        _, events, seen = await self.change({"components": {"code": "terminal"}})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "components")
        self.assertEqual(card["before"]["artDirection"]["components"], PARTS)
        self.assertEqual(card["after"]["artDirection"]["components"], {**PARTS, "code": "terminal"})
        self.assertEqual(card["after"]["artDirection"]["concept"], CONCEPT)
        # nothing else moved
        self.assertEqual({**card["after"], "artDirection": 0}, {**card["before"], "artDirection": 0})
        [put] = self.puts()
        self.assertEqual((put[2]["source"], put[2]["spec"]), ("COZX", card["after"]))
        self.assertEqual(self.learning.version, 2)
        self.assertIn("saved", self.told(seen))

    async def test_the_undo_payload_is_the_style_before_and_the_style_saved_is_the_one_after(self):
        before = {**copy.deepcopy(ARTFUL)}
        await self.prime(artDirection=before)
        _, events, _ = await self.change({"components": {"frame": "minimal", "heading": "number", "list": "dash"}})
        [card] = self.named(events, "style_changed")
        # the card keeps the whole style before: saving it again is the undo, the way the other kinds work
        self.assertEqual(card["before"]["artDirection"], ARTFUL)
        self.assertEqual(self.learning.style, card["after"])
        self.assertEqual(card["after"]["artDirection"]["components"],
                         {**PARTS, "frame": "minimal", "heading": "number", "list": "dash"})
        self.assertEqual(set(card), {"kind", "before", "after"})

    async def test_a_course_with_an_art_direction_but_no_parts_yet_gets_the_named_part(self):
        await self.prime(artDirection={"concept": CONCEPT, "avoid": ["Bóng đổ", "Thẻ"]})
        _, events, _ = await self.change({"components": {"frame": "minimal"}})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["after"]["artDirection"]["components"], {"frame": "minimal"})
        self.assertEqual(card["after"]["artDirection"]["avoid"], ["Bóng đổ", "Thẻ"])

    async def test_a_course_without_an_art_direction_changes_nothing_and_offers_one(self):
        await self.prime()
        _, events, seen = await self.change({"components": {"code": "terminal"}})
        self.assertEqual((self.named(events, "style_changed"), self.puts()), ([], []))
        self.assertIn("no art direction yet", self.told(seen))
        self.assertIn("design_course_art", self.told(seen))

    async def test_a_course_on_its_template_is_not_touched(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        self.learning.source = "TEMPLATE"
        _, events, seen = await self.change({"components": {"code": "terminal"}})
        self.assertEqual((self.named(events, "style_changed"), self.puts()), ([], []))
        self.assertIn("PowerPoint template", self.told(seen))

    async def test_the_same_style_again_is_not_saved(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        _, events, seen = await self.change({"components": {"code": "numbered"}})
        self.assertEqual((self.named(events, "style_changed"), self.puts()), ([], []))
        self.assertIn("already looks like that", self.told(seen))

    async def test_an_id_outside_the_library_or_an_empty_patch_is_sent_back(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        _, events, seen = await self.turn([("update_course_style", {"changes": {"components": {"code": "neon"}}}),
                                           ("update_course_style", {"changes": {"components": {}}}),
                                           ("update_course_style", {"changes": {"components": {"code": "slab"}}}), "x"])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        self.assertEqual(self.learning.style["artDirection"]["components"]["code"], "slab")

    async def test_the_parts_go_in_a_call_of_their_own(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        _, events, seen = await self.turn([
            ("update_course_style", {"changes": {"font": "noto-serif", "components": {"code": "slab"}}}),
            ("update_course_style", {"changes": {"components": {"code": "slab"}}}), "x"])
        self.assertEqual(len(self.puts()), 1)
        self.assertEqual(self.puts()[0][2]["spec"]["font"], "jakarta")
        self.assertIn("call of their own", self.told(seen, 1))

    async def test_a_new_backdrop_like_paper_goes_through_the_plain_patch(self):
        await self.prime()
        _, events, _ = await self.change({"backdrop": "paper"})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["after"]["backdrop"], "paper")
        self.assertNotIn("kind", card)

    async def test_an_editor_who_may_not_save_is_told_so(self):
        await self.prime(artDirection=copy.deepcopy(ARTFUL))
        self.learning.put_status = 403
        _, events, seen = await self.change({"components": {"frame": "minimal"}})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager can change the look", self.told(seen))

    def test_the_instructions_list_the_parts_and_tell_how_to_drop_the_progress_bar(self):
        from app.agent.registry import registry

        text = registry.get("instructor.lesson_author").instructions
        for word in ("terminal: A terminal window", "numerals", "kicker", "[progress: none]", "only `components`",
                     "a frame whose progress is none"):
            self.assertIn(word, text)
        self.assertEqual(set(StyleChanges.model_fields["components"].annotation.__args__[0].model_fields), set(COMPONENT_PARTS))


class FitRoomTest(unittest.TestCase):
    """The text a set is fitted to is what is left after the room the heading, code and list styles take."""

    def variant(self, kind="bullets"):
        variant = copy.deepcopy(variant_of(reference("family-a"), kind))
        variant["id"] = "probe"
        return variant

    def problems(self, kind, variant, scenes, components=None):
        return check_variant(kind, variant, scenes, components=components).problems

    def test_a_style_with_no_room_taken_and_no_style_at_all_check_the_same(self):
        for components in (None, {}, {"heading": "plain", "code": "card", "list": "plain"},
                           {"heading": "no-such-style", "code": "no-such-style", "list": "no-such-style"}):
            self.assertEqual(room_of(components), {"heading": {}, "code": {"top": 0, "left": 0}, "lines": {}})

    def test_the_room_is_what_the_library_says(self):
        room = room_of({"heading": "kicker", "code": "terminal", "list": "numerals"})
        self.assertEqual(room, {"heading": {"top": 0.045}, "code": {"top": 0.05, "left": 0}, "lines": {"marker": 0.08}})
        self.assertEqual(room_of({"heading": "number"})["heading"], {"left": 0.075})

    def test_a_numerals_list_flags_lines_that_fitted_with_plain_numbers(self):
        scene = {"kind": "bullets", "heading": "Ghi nhớ", "lines": ["Một", "Hai ba bốn năm sáu bảy tám chín mười"]}
        variant = self.variant()
        lines = region_of(variant, "lines")
        lines["items"] = {**(lines.get("items") or {}), "marker": "number", "gap": "tight"}
        # the narrowest region whose text still fits with the plain number marker
        for cols in range(2, 25):
            lines["at"] = {**lines["at"], "colSpan": cols, "rowSpan": 2}
            if self.problems("bullets", variant, [scene]) == [] or cols == 24:
                break
        self.assertEqual(self.problems("bullets", variant, [scene]), [])
        self.assertEqual(self.problems("bullets", variant, [scene], {"list": "plain"}), [])
        flagged = self.problems("bullets", variant, [scene], {"list": "numerals"})
        self.assertTrue(any("lines region" in p and "room the course's list style takes" in p for p in flagged), flagged)

    def test_a_list_marker_of_another_kind_is_not_widened_by_numerals(self):
        scene = {"kind": "bullets", "heading": "Ghi nhớ", "lines": ["Một", "Hai ba bốn năm sáu bảy tám chín mười"]}
        variant = self.variant()
        lines = region_of(variant, "lines")
        lines["items"] = {**(lines.get("items") or {}), "marker": "dot", "gap": "tight"}
        for cols in range(2, 25):
            lines["at"] = {**lines["at"], "colSpan": cols, "rowSpan": 2}
            if self.problems("bullets", variant, [scene]) == []:
                break
        self.assertEqual(self.problems("bullets", variant, [scene], {"list": "numerals"}), [])

    def tight_heading(self, text="Khi nào nên đánh chỉ mục cho một bảng rất lớn"):
        """A bullets variant whose heading region (h2, two rows) is the narrowest the plain heading still fits."""
        scene = {"kind": "bullets", "heading": text, "lines": ["a", "b"]}
        variant = self.variant()
        region = region_of(variant, "heading")
        region["step"] = "h2"
        for cols in range(2, 25):
            region["at"] = {**region["at"], "colSpan": cols, "rowSpan": 2}
            if not self.heading_problems(variant, scene):
                break
        return variant, scene

    def heading_problems(self, variant, scene, components=None):
        return [p for p in self.problems("bullets", variant, [scene], components) if "heading region" in p]

    def test_a_kicker_heading_flags_a_heading_that_fitted_before(self):
        variant, scene = self.tight_heading()
        self.assertEqual(self.heading_problems(variant, scene), [])
        self.assertEqual(self.heading_problems(variant, scene, {"heading": "plain"}), [])
        # an underline takes room below, a kicker above
        self.assertTrue(self.heading_problems(variant, scene, {"heading": "underline"}))
        found = self.heading_problems(variant, scene, {"heading": "kicker"})
        self.assertEqual(len(found), 1, found)
        self.assertIn("room the course's heading style takes", found[0])

    def test_a_number_badge_takes_width(self):
        variant, scene = self.tight_heading()
        self.assertTrue(self.heading_problems(variant, scene, {"heading": "number"}))

    def test_a_terminal_bar_and_a_gutter_take_room_from_the_code(self):
        scene = {"kind": "code", "heading": "Lọc", "lines": ["Chú ý"], "code": "SELECT name, price FROM products WHERE x = 1"}
        variant = self.variant("code")
        region = region_of(variant, "code")
        # the fewest rows and columns that hold the code with the default style
        base = code_room([scene])
        region["at"] = {**region["at"], "colSpan": base[0], "rowSpan": base[1]}
        self.assertEqual([p for p in self.problems("code", variant, [scene]) if "code region" in p], [])
        with_gutter = code_room([scene], components={"code": "numbered"})
        with_bar = code_room([scene], components={"code": "terminal"})
        self.assertGreater(with_gutter[0], base[0])
        self.assertGreaterEqual(with_gutter[1], base[1])
        self.assertGreaterEqual(with_bar[1], base[1])
        flagged = self.problems("code", variant, [scene], {"code": "numbered"})
        self.assertTrue(any("code region" in p and "room the course's code style takes" in p for p in flagged), flagged)

    def test_the_set_check_fits_every_variant_to_the_courses_parts(self):
        scenes = [{"kind": "bullets", "heading": "Khi nào nên đánh chỉ mục cho một bảng rất lớn", "lines": ["a", "b"]}]
        raw = copy.deepcopy(reference("cards"))
        variant = variant_of(raw, "bullets")
        heading = region_of(variant, "heading")
        heading["step"] = "h2"
        for cols in range(2, 25):
            heading["at"] = {**heading["at"], "colSpan": cols, "rowSpan": 2}
            if not [p for p in check_layout_set(raw, scenes).problems if "heading region" in p]:
                break
        self.assertEqual(check_layout_set(raw, scenes).problems, [])
        self.assertEqual(check_layout_set(raw, scenes, components={"heading": "plain", "code": "card"}).problems, [])
        found = check_layout_set(raw, scenes, components={"heading": "kicker"}).problems
        self.assertEqual(len(found), 1, found)
        self.assertIn(f"bullets variant {variant['id']}", found[0])
        # the reference sets keep slack for every part style the library has
        for style in ("kicker", "number"):
            self.assertEqual(check_layout_set(reference("cards"), components={"heading": style}).problems, [])
        # `fit=False` (a set read where the course's text is not known) never looks at the room
        self.assertEqual(check_layout_set(raw, scenes, fit=False, components={"heading": "kicker"}).problems, [])


if __name__ == "__main__":
    unittest.main()
