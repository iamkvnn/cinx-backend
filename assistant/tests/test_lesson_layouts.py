"""CozX's layout sets and pages (spec ai-lesson-styles, UC-AIS-07, BR-AIS-21..25, 29): the check every set and page passes
on the 24 x 12 grid (an older set read by scaling), the writer's single send-back, and the tools against a mocked learning."""

import copy
import json
import unittest
from unittest.mock import patch

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

import httpx
from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel

from app.lesson_drafts.contract import contract_dir
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.layout_check import (KINDS, check_layout_set, check_variant, new_set_id, on_fine_grid, sample_of,
                                            wrapped_lines)
from app.lesson_drafts.layout_writer import design_page, design_prompt, design_set, page_prompt, revise_variant
from app.lesson_drafts.schemas import FAMILY_A
from app.lesson_drafts.service import AgentDraftAccess
from app.tools.http import ServiceClient
from tests.test_lesson_style_tools import CHECK_URL, DEFAULT, STYLE_URL, StyleToolsBase


def reference(name: str) -> dict:
    return json.loads((contract_dir() / "layouts" / f"{name}.json").read_text(encoding="utf-8"))


def variant_of(layout_set: dict, kind: str, index: int = 0) -> dict:
    return layout_set["variants"][kind][index]


def region_of(variant: dict, role: str) -> dict:
    return next(r for r in variant["regions"] if r["role"] == role)


def answer(layout_set: dict) -> dict:
    """What the layout writer returns: the set without its id and grid."""
    return {key: value for key, value in layout_set.items() if key not in ("id", "grid")}


def problems_of(layout_set: dict, scenes=None) -> list[str]:
    return check_layout_set(layout_set, scenes).problems


def at(col, row, col_span, row_span) -> dict:
    return {"col": col, "row": row, "colSpan": col_span, "rowSpan": row_span}


def legacy(layout_set: dict) -> dict:
    """The set as sets were before the 24 x 12 grid: halved cells, no `grid`."""
    older = copy.deepcopy(layout_set)
    older.pop("grid", None)
    for variants in older["variants"].values():
        for variant in variants:
            for part in [*variant["regions"], *variant.get("decor", [])]:
                cell = part["at"]
                part["at"] = at((cell["col"] + 1) // 2, (cell["row"] + 1) // 2, max(1, cell["colSpan"] // 2),
                                max(1, cell["rowSpan"] // 2))
    return older


class ReferenceSetsTest(unittest.TestCase):
    def test_every_reference_set_of_the_contract_passes_the_check(self):
        files = sorted((contract_dir() / "layouts").glob("*.json"))
        self.assertGreaterEqual(len(files), 6)
        for path in files:
            with self.subTest(set=path.stem):
                checked = check_layout_set(json.loads(path.read_text(encoding="utf-8")))
                self.assertEqual((checked.problems, checked.clamped), ([], []))
                self.assertTrue(checked.ok)

    def test_family_a_is_redrawn_with_its_ten_variants_and_each_says_when_it_suits(self):
        family = reference("family-a")
        self.assertEqual(sum(len(v) for v in family["variants"].values()), 10)
        ids = {v["id"] for vs in family["variants"].values() for v in vs}
        self.assertFalse(ids & FAMILY_A)
        self.assertTrue(all(v["useWhen"] for vs in family["variants"].values() for v in vs))

    def test_the_example_styles_with_a_layout_set_carry_a_set_that_passes(self):
        for name in ("cards-layout", "diagram-layout"):
            style = json.loads((contract_dir() / "examples" / f"{name}.json").read_text(encoding="utf-8"))
            with self.subTest(example=name):
                self.assertTrue(check_layout_set(style["layoutSet"]).ok)

    def test_a_course_with_long_real_text_still_fits_the_reference_sets(self):
        scenes = [{"kind": "bullets", "heading": "Khi nào nên đánh chỉ mục cho một bảng lớn", "lines": [
            "Cột thường xuyên xuất hiện trong mệnh đề WHERE của truy vấn", "Cột dùng để nối hai bảng với nhau",
            "Cột dùng để sắp xếp kết quả trả về", "Không đánh chỉ mục cho bảng quá nhỏ"]}]
        for name in ("family-a", "editorial", "cards"):
            with self.subTest(set=name):
                self.assertEqual(problems_of(reference(name), scenes), [])

    def test_an_older_set_without_a_grid_is_read_by_scaling_its_cells_by_two(self):
        older = legacy(reference("cards"))
        checked = check_layout_set(older)
        self.assertTrue(checked.ok, checked.problems)
        self.assertEqual(checked.layout_set["grid"], {"cols": 24, "rows": 12})
        # a cell of 12 x 6 doubled
        heading = region_of(variant_of(older, "bullets"), "heading")["at"]
        scaled = region_of(variant_of(checked.layout_set, "bullets"), "heading")["at"]
        self.assertEqual((scaled["col"], scaled["colSpan"]), (2 * (heading["col"] - 1) + 1, 2 * heading["colSpan"]))
        self.assertNotIn("grid", older)
        self.assertEqual(on_fine_grid(older)["grid"], {"cols": 24, "rows": 12})
        self.assertEqual(on_fine_grid(reference("cards")), reference("cards"))
        # a 12 x 6 cell past its grid is past the scaled one too
        older["variants"]["compare"][0]["regions"][1]["at"].update(col=7, colSpan=8)
        self.assertTrue(any("grid is 24 columns by 12 rows" in p for p in problems_of(older)))


class RulesTest(unittest.TestCase):
    def setUp(self):
        self.set = reference("cards")

    def check(self, mutate, scenes=None):
        broken = copy.deepcopy(self.set)
        mutate(broken)
        return check_layout_set(broken, scenes)

    def test_text_over_text_is_caught_even_on_different_layers(self):
        def overlap(s):
            region_of(variant_of(s, "bullets"), "lines")["at"]["row"] = 1
        found = self.check(overlap).problems
        self.assertTrue(any("heading and lines regions overlap: text over text" in p and "cd-grid" in p for p in found), found)

        def layered(s):
            region_of(variant_of(s, "bullets"), "lines")["at"]["row"] = 2
            region_of(variant_of(s, "bullets"), "lines")["layer"] = 3
        self.assertTrue(any("text over text" in p for p in self.check(layered).problems))

    def test_text_over_an_illustration_needs_a_surface_and_the_illustration_itself_may_sit_under_it(self):
        def beside(s):
            variant = variant_of(s, "bullets", 0)
            variant["regions"].append({"role": "illustration", "at": at(17, 4, 8, 8)})
            region_of(variant, "lines")["at"].update(colSpan=14)
        self.assertEqual(self.check(beside).problems, [])

        def under_bare(s):
            variant = variant_of(s, "bullets", 0)
            variant["regions"].append({"role": "illustration", "at": at(15, 4, 8, 8)})
            region_of(variant, "lines")["items"].pop("surface")
        found = self.check(under_bare).problems
        self.assertTrue(any("text over an illustration needs a surface" in p for p in found), found)

        def under_card(s):
            variant = variant_of(s, "bullets", 0)
            variant["regions"].append({"role": "illustration", "at": at(15, 4, 8, 8), "layer": 0})
            region_of(variant, "lines")["layer"] = 2
        self.assertEqual(self.check(under_card).problems, [])

    def test_decor_may_overlap_regions(self):
        def under(s):
            variant_of(s, "bullets")["decor"] = [{"shape": "rect", "at": at(1, 1, 24, 12), "fill": "soft", "opacity": 0.3}]
        self.assertEqual(self.check(under).problems, [])

    def test_a_cell_one_past_the_grid_is_pulled_back_in(self):
        def past(s):
            region_of(variant_of(s, "compare"), "columns")["at"].update(col=2, colSpan=24)
        checked = self.check(past)
        self.assertTrue(checked.ok, checked.problems)
        self.assertEqual(len(checked.clamped), 1)
        self.assertIn("pulled back inside the grid", checked.clamped[0])
        self.assertEqual(region_of(variant_of(checked.layout_set, "compare"), "columns")["at"]["colSpan"], 23)

    def test_a_cell_further_out_is_a_problem_not_a_clamp(self):
        def far(s):
            region_of(variant_of(s, "compare"), "columns")["at"].update(col=10, colSpan=24)
        checked = self.check(far)
        self.assertEqual(checked.clamped, [])
        self.assertTrue(any("grid is 24 columns by 12 rows" in p for p in checked.problems), checked.problems)

    def test_rows_past_the_grid_are_clamped_like_columns(self):
        def low(s):
            region_of(variant_of(s, "code"), "code")["at"].update(row=4, rowSpan=10)
        self.assertEqual(len(self.check(low).clamped), 1)

    def test_a_bleeding_decor_may_run_past_the_edge_but_must_start_inside(self):
        def bleed(s):
            variant_of(s, "title", 1)["decor"] = [{"shape": "rect", "at": at(20, 1, 8, 12), "fill": "brand",
                                                   "opacity": 0.9, "bleed": True}]
        self.assertEqual(self.check(bleed).problems, [])

        def no_bleed(s):
            variant_of(s, "title", 1)["decor"] = [{"shape": "rect", "at": at(20, 1, 8, 12), "fill": "brand",
                                                   "opacity": 0.9}]
        self.assertTrue(any("rect decor ends at column 27" in p for p in self.check(no_bleed).problems))

        def outside(s):
            variant_of(s, "title", 1)["decor"] = [{"shape": "rect", "at": at(25, 1, 2, 2), "fill": "soft", "bleed": True}]
        self.assertIsNone(self.check(outside).layout_set)

    def test_a_polygon_needs_points_and_a_path_needs_d_in_the_box(self):
        def polygon(points):
            def mutate(s):
                shape = {"shape": "polygon", "at": at(15, 1, 10, 12), "fill": "brand", "opacity": 0.9, "bleed": True}
                if points is not None:
                    shape["points"] = points
                variant_of(s, "title", 1)["decor"] = [shape]
            return mutate

        self.assertEqual(self.check(polygon("30,0 100,0 100,100 0,100")).problems, [])
        bare = self.check(polygon(None))
        self.assertEqual(bare.problems, [])
        self.assertEqual(variant_of(bare.layout_set, "title", 1)["decor"], [])
        self.assertTrue(any("at least three" in p for p in self.check(polygon("0,0 100,0")).problems))
        self.assertTrue(any("0-100 box" in p for p in self.check(polygon("0,0 100,0 250,100")).problems))

        def path(d):
            def mutate(s):
                shape = {"shape": "path", "at": at(15, 1, 10, 12), "fill": "soft", "bleed": True}
                if d is not None:
                    shape["d"] = d
                variant_of(s, "title", 1)["decor"] = [shape]
            return mutate

        self.assertEqual(self.check(path("M0 100 L50 0 L100 100 Z")).problems, [])
        self.assertEqual(self.check(path(None)).problems, [])
        self.assertIsNone(self.check(path("M0 0 <script>")).layout_set)

    def test_layers_and_turns_have_limits_and_body_text_and_code_are_never_turned(self):
        def turn(degrees, role="heading"):
            def mutate(s):
                region_of(variant_of(s, "bullets"), role)["rotate"] = degrees
            return mutate

        self.assertEqual(self.check(turn(8)).problems, [])
        self.assertTrue(any("turns 20 degrees; at most 12" in p for p in self.check(turn(20)).problems))
        self.assertTrue(any("never turn body text or code" in p for p in self.check(turn(5, "lines")).problems))
        self.assertIsNone(self.check(lambda s: region_of(variant_of(s, "bullets"), "heading").update(layer=9)).layout_set)

    def test_the_roles_come_from_the_metrics_and_a_quote_may_lead_in_place_of_a_heading(self):
        def drop(s):
            variant_of(s, "bullets")["regions"] = [r for r in variant_of(s, "bullets")["regions"] if r["role"] != "lines"]
        self.assertTrue(any("no lines region" in p for p in self.check(drop).problems))

        def extra(s):
            variant_of(s, "title")["regions"].append({"role": "lines", "at": at(1, 11, 8, 2)})
        self.assertTrue(any("a title scene has no lines" in c for c in self.check(extra).clamped))

        def quote(s):
            variant = variant_of(s, "bullets", 0)
            variant["regions"] = [{"role": "quote", "at": at(1, 1, 12, 5), "step": "h1"},
                                  {"role": "lines", "at": at(14, 1, 11, 12), "items": {"flow": "stack"}}]
        self.assertEqual(self.check(quote).problems, [])

        def label(s):
            variant_of(s, "code")["regions"].append({"role": "label", "at": at(17, 9, 6, 1), "surface": "tint"})
        # a label never needs a heading to stand in for: the heading is still there
        self.assertEqual(self.check(label).problems, [])

        def code_picture(s):
            variant_of(s, "code", 0)["regions"].append({"role": "illustration", "at": at(18, 10, 7, 3)})
        # a code page may carry a small diagram (layout guide)
        self.assertEqual(self.check(code_picture).problems, [])

    def test_one_region_per_role(self):
        def twice(s):
            variant_of(s, "bullets")["regions"].append({"role": "heading", "at": at(1, 12, 8, 1)})
        self.assertTrue(any("2 heading regions" in p for p in self.check(twice).problems))

    def test_a_decor_turned_too_far_or_without_a_fill_is_mended_not_sent_back(self):
        def slips(s):
            variant_of(s, "title")["decor"] = [
                {"shape": "band", "at": at(1, 1, 24, 2), "fill": "brand", "rotate": -90},
                {"shape": "glyph", "at": at(1, 1, 3, 3), "glyph": {"source": "sceneNumber"}},
            ]
        checked = self.check(slips)
        self.assertNotEqual(checked.layout_set, None, checked.problems)
        band, glyph = variant_of(checked.layout_set, "title")["decor"]
        self.assertEqual((band["rotate"], glyph["fill"]), (-45, "accent"))
        self.assertTrue(any("pulled back to -45" in c for c in checked.clamped), checked.clamped)
        self.assertTrue(any("given the accent" in c for c in checked.clamped), checked.clamped)

    def test_ids_are_unique_in_the_set_and_never_a_name_scenes_already_use(self):
        def same(s):
            variant_of(s, "bullets", 1)["id"] = variant_of(s, "bullets", 0)["id"]
        checked = self.check(same)
        self.assertFalse(any("used twice" in p for p in checked.problems))
        self.assertTrue(any("used twice: renamed" in c for c in checked.clamped))

        def across(s):
            variant_of(s, "code", 0)["id"] = variant_of(s, "bullets", 0)["id"]
        checked = self.check(across)
        ids = [v["id"] for vs in checked.layout_set["variants"].values() for v in vs]
        self.assertEqual(len(ids), len(set(ids)))

    def test_shapes_with_no_geometry_and_regions_the_kind_never_has_are_dropped(self):
        def strays(s):
            title = variant_of(s, "title")
            title.setdefault("decor", []).extend([{"shape": "polygon", "at": at(1, 1, 24, 12), "fill": "soft"},
                                                  {"shape": "path", "at": at(1, 1, 24, 12), "fill": "soft"}])
            title["regions"].append({"role": "code", "at": at(1, 11, 4, 2)})
        checked = self.check(strays)
        self.assertEqual(checked.problems, [])
        title = variant_of(checked.layout_set, "title")
        self.assertFalse(any(d["shape"] in ("polygon", "path") and not (d.get("points") or d.get("d"))
                             for d in title.get("decor", [])))
        self.assertNotIn("code", [r["role"] for r in title["regions"]])
        self.assertEqual(sum("no geometry dropped" in c for c in checked.clamped), 2)

        for name in ("spotlight", "slot-2"):
            with self.subTest(name=name):
                def named(s):
                    variant_of(s, "bullets", 0)["id"] = name
                self.assertTrue(any("name scenes already use" in p for p in self.check(named).problems))

    def test_two_to_six_variants_per_kind_and_each_needs_a_use_when(self):
        def one(s):
            s["variants"]["takeaway"] = s["variants"]["takeaway"][:1]
        self.assertTrue(any("takeaway: 1 variants" in p for p in self.check(one).problems))

        def six(s):
            more = []
            for n in range(6):
                copy_ = copy.deepcopy(s["variants"]["takeaway"][0])
                copy_["id"] = f"k-{n}"
                more.append(copy_)
            s["variants"]["takeaway"] = more
        self.assertEqual(self.check(six).problems, [])

        def seven(s):
            s["variants"]["takeaway"] = (s["variants"]["takeaway"] * 4)[:7]
        # seven is refused by the shape before any rule runs
        self.assertIsNone(self.check(seven).layout_set)

        def silent(s):
            variant_of(s, "takeaway", 0).pop("useWhen")
        broken = self.check(silent)
        self.assertIsNone(broken.layout_set)
        self.assertTrue(any("useWhen" in p for p in broken.problems), broken.problems)

    def test_limits_on_regions_and_decor(self):
        def decor(s):
            variant_of(s, "title")["decor"] = [{"shape": "line", "at": at(1, 1, 1, 1), "fill": "line"}] * 9
        self.assertIsNone(self.check(decor).layout_set)

        def regions(s):
            variant_of(s, "title")["regions"] += [{"role": "label", "at": at(1, 12, 2, 1)}] * 10
        self.assertIsNone(self.check(regions).layout_set)

    def test_a_shape_the_schema_refuses_comes_back_as_problems(self):
        def bad(s):
            variant_of(s, "title")["regions"][0]["step"] = "huge"
            variant_of(s, "title")["id"] = "Bad Id"
        checked = self.check(bad)
        self.assertFalse(checked.ok)
        self.assertTrue(any("step" in p for p in checked.problems), checked.problems)
        self.assertFalse(check_layout_set({"id": "x"}).ok)

    def test_items_belong_on_lines_and_columns_only_and_grids_go_to_four_columns(self):
        def items(s):
            region_of(variant_of(s, "title"), "heading")["items"] = {"flow": "stack"}
        self.assertTrue(any("items belong on lines and columns" in p for p in self.check(items).problems))

        def four(s):
            region_of(variant_of(s, "bullets"), "lines")["items"] = {"flow": "grid", "columns": 4, "surface": "card"}
        self.assertEqual(self.check(four).problems, [])

        def five(s):
            region_of(variant_of(s, "bullets"), "lines")["items"] = {"flow": "grid", "columns": 5}
        self.assertIsNone(self.check(five).layout_set)


class PageTest(unittest.TestCase):
    """One scene's own page: a variant checked like a set's, fitted to that scene alone."""

    def page(self):
        return {**copy.deepcopy(variant_of(reference("cards"), "bullets", 0)), "id": "pg-1"}

    def test_a_page_is_checked_with_the_same_rules(self):
        self.assertTrue(check_variant("bullets", self.page()).ok)
        page = self.page()
        region_of(page, "lines")["at"]["row"] = 1
        self.assertTrue(any("text over text" in p for p in check_variant("bullets", page).problems))
        page = self.page()
        page["regions"] = [r for r in page["regions"] if r["role"] != "heading"]
        self.assertTrue(any("no heading region" in p for p in check_variant("bullets", page).problems))
        self.assertFalse(check_variant("bullets", {"id": "pg-1"}).ok)

    def test_a_page_is_fitted_to_its_own_scene_and_structure_alone_skips_the_fit(self):
        scene = {"kind": "bullets", "heading": "Một tiêu đề dài đến mức không thể nằm gọn " * 6, "lines": ["a"]}
        self.assertTrue(any("cannot hold the course's text" in p for p in check_variant("bullets", self.page(), [scene]).problems))
        self.assertTrue(check_variant("bullets", self.page(), [scene], fit=False).ok)
        self.assertTrue(check_layout_set(reference("cards"), [scene], fit=False).ok)

    def test_a_label_is_a_chip_a_one_row_region_with_a_surface_fits_one_line_of_caption_text(self):
        page = self.page()
        page["regions"].append({"role": "label", "at": at(1, 12, 6, 1), "surface": "tint", "step": "caption"})
        region_of(page, "lines")["at"]["rowSpan"] = 8
        scene = {"kind": "bullets", "heading": "Tiêu đề", "lines": ["a"], "label": "Bước một"}
        self.assertTrue(check_variant("bullets", page, [scene]).ok)
        # the same text in a region too narrow for one line does not
        region_of(page, "label")["at"]["colSpan"] = 1
        self.assertTrue(any("label region" in p for p in check_variant("bullets", page, [scene]).problems))
        # a scene without a label has nothing to fit
        self.assertTrue(check_variant("bullets", page, [{**scene, "label": None}]).ok)


class FitTest(unittest.TestCase):
    def setUp(self):
        self.set = reference("cards")

    def scenes(self, **fields):
        return [{"kind": "bullets", "heading": "Tiêu đề", "lines": ["một", "hai"], **fields}]

    def test_a_heading_too_long_for_its_region_is_caught_with_the_text_named(self):
        heading = "Một tiêu đề dài đến mức không thể nằm gọn trong một hàng của trang " * 4
        found = problems_of(self.set, self.scenes(heading=heading))
        self.assertTrue(any("heading region" in p and "cannot hold the course's text" in p for p in found), found)
        self.assertTrue(any("Một tiêu đề dài" in p for p in found))

    def test_lines_that_do_not_fit_the_stack_are_caught(self):
        long_line = "một dòng rất dài " * 12
        found = problems_of(self.set, self.scenes(lines=[long_line] * 6))
        self.assertTrue(any("lines region" in p for p in found), found)

    def test_a_code_line_wider_than_the_block_is_caught(self):
        code = [{"kind": "code", "heading": "Code", "lines": ["x"], "code": "SELECT " + "a" * 160}]
        found = problems_of(self.set, code)
        self.assertTrue(any("code region" in p and "wider than the region" in p for p in found), found)

    def test_too_many_code_lines_for_the_rows_are_caught(self):
        code = [{"kind": "code", "heading": "Code", "lines": ["x"], "code": "\n".join(["SELECT 1;"] * 40)}]
        self.assertTrue(any("code region" in p for p in problems_of(self.set, code)))

    def test_compare_columns_with_long_items_are_caught(self):
        item = "một mục dài " * 10
        compare = [{"kind": "compare", "heading": "So sánh", "lines": [],
                    "columns": [{"title": "A", "items": [item] * 6}, {"title": "B", "items": [item] * 6}]}]
        self.assertTrue(any("columns region" in p for p in problems_of(self.set, compare)))

    def test_the_smallest_size_is_what_counts_so_text_that_only_fits_shrunk_passes(self):
        # cd-split's heading: 12 columns at display; fits in two rows only when shrunk to 75 %
        heading = ("tiêu đề " * 3).strip()
        found = problems_of(self.set, [{"kind": "title", "heading": heading, "lines": []}])
        self.assertEqual(found, [])
        self.assertTrue(problems_of(self.set, [{"kind": "title", "heading": (heading + " ") * 12, "lines": []}]))

    def test_a_quote_region_takes_the_first_line_and_lines_beside_it_the_rest(self):
        quote = {"id": "q-1", "name": "Trích", "useWhen": "one statement worth a quote", "regions": [
            {"role": "heading", "at": at(1, 1, 24, 2), "step": "h2"},
            {"role": "quote", "at": at(1, 3, 12, 6), "step": "h2"},
            {"role": "lines", "at": at(14, 3, 11, 10), "items": {"flow": "stack", "marker": "number"}}]}
        long_first = "một câu dài để trích " * 3
        scene = {"kind": "bullets", "heading": "H", "lines": [long_first, "hai", "ba"]}
        self.assertEqual(check_variant("bullets", quote, [scene]).problems, [])
        crowded = {**quote, "regions": [quote["regions"][0], {**quote["regions"][1], "at": at(1, 3, 3, 1)}, quote["regions"][2]]}
        self.assertTrue(any("quote region" in p for p in check_variant("bullets", crowded, [scene]).problems))

    def test_the_sample_keeps_the_longest_scenes_and_defaults_for_a_missing_kind(self):
        scenes = [{"kind": "bullets", "heading": "a", "lines": []}, {"kind": "bullets", "heading": "bbbbbb", "lines": ["x"]}]
        sample = sample_of(scenes)
        self.assertEqual({s["kind"] for s in sample}, set(KINDS))
        self.assertEqual([s["heading"] for s in sample if s["kind"] == "bullets"], ["bbbbbb", "a"])
        self.assertEqual(sample_of(None)[0]["kind"], "title")

    def test_wrapped_lines_breaks_at_words_and_splits_a_word_longer_than_a_line(self):
        self.assertEqual(wrapped_lines("aa bb cc", 5), 2)
        self.assertEqual(wrapped_lines("aaaaaaaaaa", 4), 3)
        self.assertEqual(wrapped_lines("", 4), 1)
        self.assertEqual(wrapped_lines("ab cdefghij k", 4), 4)


class ContrastRulesTest(unittest.TestCase):
    """Rules learning's palette check cannot make: it knows colour pairs, not which roles a region puts text on."""

    def setUp(self):
        self.set = reference("editorial")

    def check(self, mutate):
        broken = copy.deepcopy(self.set)
        mutate(broken)
        return check_layout_set(broken).problems

    def test_small_text_straight_on_a_brand_page_needs_a_surface(self):
        def brand_page(s):
            variant = variant_of(s, "bullets", 0)
            variant["background"] = "brand"
        found = self.check(brand_page)
        self.assertTrue(any("lines text at body size sits straight on a brand page" in p for p in found), found)

        def with_cards(s):
            variant = variant_of(s, "bullets", 0)
            variant["background"] = "brand"
            region_of(variant, "lines")["items"]["surface"] = "card"
            region_of(variant, "heading").pop("tone", None)
        self.assertEqual(self.check(with_cards), [])

    def test_a_region_surface_counts_as_much_as_an_items_surface(self):
        def surfaced(s):
            variant = variant_of(s, "title", 1)
            variant["background"] = "brand"
            region_of(variant, "subtitle")["surface"] = "tint"
        self.assertEqual(self.check(surfaced), [])

    def test_a_deep_page_is_fine_because_learning_checks_white_on_deep_at_aa(self):
        # ed-dark and ed-close keep their small text straight on deep
        self.assertEqual(self.check(lambda s: None), [])

    def test_brand_tone_is_for_headings_not_for_body_or_caption_text(self):
        def tone(s):
            region_of(variant_of(s, "bullets", 0), "lines")["tone"] = "brand"
        self.assertTrue(any("brand tone is for headings" in p for p in self.check(tone)))

        def heading(s):
            region_of(variant_of(s, "bullets", 0), "heading")["tone"] = "brand"
        self.assertEqual(self.check(heading), [])

    def test_text_without_a_surface_over_strong_decor_is_caught(self):
        def over(s):
            variant_of(s, "bullets", 0)["decor"] = [{"shape": "rect", "at": at(1, 1, 8, 6), "fill": "brand", "opacity": 0.9}]
        found = self.check(over)
        self.assertTrue(any("text over decor needs a surface" in p and "heading" in p for p in found), found)

    def test_soft_or_faint_decor_under_text_is_fine_and_a_surface_fixes_it(self):
        def soft(s):
            variant_of(s, "bullets", 0)["decor"] = [{"shape": "rect", "at": at(1, 1, 8, 6), "fill": "soft", "opacity": 0.9}]
        self.assertEqual(self.check(soft), [])

        def faint(s):
            variant_of(s, "bullets", 0)["decor"] = [{"shape": "circle", "at": at(1, 1, 8, 6), "fill": "accent", "opacity": 0.2}]
        self.assertEqual(self.check(faint), [])

        def gradient(s):
            variant_of(s, "bullets", 0)["decor"] = [{"shape": "rect", "at": at(1, 1, 8, 6), "fill": "soft", "opacity": 0.9,
                                                     "gradient": {"to": "brand", "angle": 45}}]
        self.assertTrue(any("text over decor" in p for p in self.check(gradient)))

        def carded(s):
            variant = variant_of(s, "bullets", 0)
            variant["decor"] = [{"shape": "rect", "at": at(1, 1, 8, 6), "fill": "deep"}]
            region_of(variant, "heading")["surface"] = "card"
        self.assertEqual(self.check(carded), [])

    def test_a_slanted_polygon_that_barely_touches_a_region_does_not_count_as_under_it(self):
        def slash(points):
            def mutate(s):
                variant_of(s, "title", 0)["decor"] = [{"shape": "polygon", "at": at(19, 1, 6, 12), "fill": "brand",
                                                       "opacity": 0.9, "points": points}]
            return mutate

        # the cover's heading ends at column 20: a thin wedge on the right never reaches it, a full panel does
        self.assertEqual(self.check(slash("100,0 100,0 100,100 70,100")), [])
        self.assertTrue(any("text over decor" in p for p in self.check(slash("0,0 100,0 100,100 0,100"))))

    def test_on_a_dark_page_brand_and_deep_decor_stay_in_the_pages_own_range_but_accent_does_not(self):
        def deep_page(fill):
            def mutate(s):
                variant = variant_of(s, "title", 1)
                variant["background"] = "deep"
                variant["decor"] = [{"shape": "circle", "at": at(1, 1, 12, 12), "fill": fill, "opacity": 0.5}]
            return mutate

        self.assertEqual(self.check(deep_page("brand")), [])
        self.assertTrue(any("accent circle" in p for p in self.check(deep_page("accent"))))


def scripted(answers: list):
    """A model that answers with each item in turn: a dict is sent as JSON, a str as is."""
    prompts: list[str] = []

    async def respond(messages, info):
        prompts.append(str(messages[-1].parts[-1].content))
        step = answers.pop(0)
        return ModelResponse(parts=[TextPart(step if isinstance(step, str) else json.dumps(step, ensure_ascii=False))])

    return FunctionModel(function=respond), prompts


def broken_set() -> dict:
    """The cards set with one overlap (one problem)."""
    layout_set = copy.deepcopy(reference("cards"))
    region_of(variant_of(layout_set, "bullets"), "lines")["at"]["row"] = 1
    return answer(layout_set)


def worse_set() -> dict:
    layout_set = copy.deepcopy(reference("cards"))
    region_of(variant_of(layout_set, "bullets"), "lines")["at"]["row"] = 1
    region_of(variant_of(layout_set, "code"), "code")["at"].update(col=1, row=1)
    variant_of(layout_set, "takeaway")["id"] = "tiles"
    return answer(layout_set)


STYLE = DEFAULT


class WriterTest(unittest.IsolatedAsyncioTestCase):
    async def design(self, answers, scenes=None, request="nhẹ nhàng"):
        model, prompts = scripted(list(answers))
        return await design_set(request, "Cơ sở dữ liệu", STYLE, scenes, model, RunUsage()), prompts

    async def test_a_set_that_passes_is_returned_after_one_call_with_an_id(self):
        designed, prompts = await self.design([answer(reference("cards"))])
        self.assertEqual((designed.attempts, designed.problems), (1, []))
        self.assertTrue(designed.layout_set["id"].startswith("cozx-"))
        self.assertLessEqual(len(designed.layout_set["id"]), 36)
        self.assertEqual(designed.layout_set["name"], "Thẻ mềm")
        self.assertEqual(len(prompts), 1)

    async def test_the_prompt_carries_the_guide_metrics_references_course_style_and_request(self):
        _, prompts = await self.design([answer(reference("cards"))], scenes=[
            {"kind": "bullets", "heading": "Khi nào nên đánh chỉ mục", "lines": ["a" * 40]}], request="rất thoáng")
        prompt = prompts[0]
        for expected in ("Layout guide for CozX", "Grid: 24 columns by 12 rows", "Reference set \"cards\"",
                         "Reference set \"editorial\"", "Cơ sở dữ liệu", "rất thoáng", "font jakarta", "light palette",
                         "longest heading 24 characters", "the longest 40 characters"):
            self.assertIn(expected, prompt)
        self.assertNotIn("Cơ sở dữ liệu\"", design_prompt("x", "y", STYLE, None).split("THE COURSE")[0])

    async def test_a_set_that_fails_is_sent_back_with_its_problems_and_the_second_is_used(self):
        designed, prompts = await self.design([broken_set(), answer(reference("editorial"))])
        self.assertEqual((designed.attempts, designed.problems), (2, []))
        self.assertEqual(designed.layout_set["name"], "Tạp chí")
        self.assertIn("rejected", prompts[1])
        self.assertIn("heading and lines regions overlap", prompts[1])

    async def test_three_failures_keep_the_best_answer_and_apply_nothing(self):
        designed, _ = await self.design([worse_set(), worse_set(), broken_set()])
        self.assertIsNone(designed.layout_set)
        self.assertEqual(designed.attempts, 3)
        # the last had one problem, the others three: the best one's are reported
        self.assertEqual(len(designed.problems), 1)
        designed, _ = await self.design([broken_set(), worse_set(), worse_set()])
        self.assertEqual(len(designed.problems), 1)

    async def test_a_reply_that_is_not_the_shape_is_sent_back_too(self):
        designed, prompts = await self.design(["not json", answer(reference("cards"))])
        self.assertEqual((designed.attempts, designed.problems), (2, []))
        self.assertIn("did not fit the shape", prompts[1])

    async def test_small_faults_are_clamped_and_reported_not_sent_back(self):
        layout_set = copy.deepcopy(reference("cards"))
        region_of(variant_of(layout_set, "compare"), "columns")["at"].update(col=2, colSpan=24)
        designed, _ = await self.design([answer(layout_set)])
        self.assertEqual(designed.attempts, 1)
        self.assertEqual(len(designed.clamped), 1)

    async def test_the_set_is_fitted_to_the_courses_own_text(self):
        scenes = [{"kind": "bullets", "heading": "Một tiêu đề dài đến mức không thể nằm gọn " * 6, "lines": ["a"]}]
        designed, prompts = await self.design([answer(reference("cards"))] * 3, scenes)
        self.assertIsNone(designed.layout_set)
        self.assertIn("cannot hold the course's text", prompts[1])

    async def test_one_variant_is_redone_and_keeps_its_id_while_the_rest_stays(self):
        current = {**copy.deepcopy(reference("cards")), "id": "cozx-1"}
        new = copy.deepcopy(variant_of(current, "bullets", 1))
        new.update(id="something-else", name="Mới")
        model, prompts = scripted([new])
        designed = await revise_variant("bullets", "cd-stack", "đổi thành thẻ lớn", current, "Cơ sở dữ liệu", STYLE, None,
                                        model, RunUsage())
        self.assertEqual(designed.problems, [])
        bullets = designed.layout_set["variants"]["bullets"]
        self.assertEqual([v["id"] for v in bullets], ["cd-grid", "cd-stack", "cd-three"])
        self.assertEqual(bullets[1]["name"], "Mới")
        self.assertEqual(designed.layout_set["variants"]["code"], current["variants"]["code"])
        self.assertIn("cd-stack", prompts[0])
        self.assertIn("đổi thành thẻ lớn", prompts[0])


def good_answer() -> dict:
    return answer(reference("cards"))


class ToolsTest(StyleToolsBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        # a course with an art direction is laid out directly; one without gets an art direction first (ArtToolTest)
        self.learning.style = {**DEFAULT, "artDirection": {"concept": "Một trang giấy kẻ ô"}}

    async def design(self, model_steps, tool="design_course_layouts", args=None, **turn):
        args = args if args is not None else {"request": "thẻ mềm"}
        model, prompts = scripted(list(model_steps))
        self.layout_prompts = prompts
        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=model):
            return await self.turn([(tool, args), "Xong."], **turn)

    @staticmethod
    def puts(learning):
        return [c for c in learning.calls if c[0] == "PUT"]

    async def test_the_layout_writer_spends_the_turns_tokens(self):
        from pydantic_ai.usage import RequestUsage
        from sqlalchemy import select
        from app.sessions.entities import AgentTurn

        async def respond(messages, info):
            return ModelResponse(parts=[TextPart(json.dumps(good_answer(), ensure_ascii=False))],
                                 usage=RequestUsage(input_tokens=40_000, output_tokens=9_000))

        with patch("app.capabilities.instructor.lesson_author.layout_model", return_value=FunctionModel(function=respond)):
            await self.turn([("design_course_layouts", {"request": "thẻ mềm"}), "Xong."])
        async with self.sessions() as db:
            turn = (await db.scalars(select(AgentTurn))).all()[-1]
        # the inner call's tokens are part of the turn, so its credits are charged with it
        self.assertGreaterEqual(turn.input_tokens, 40_000)
        self.assertGreaterEqual(turn.output_tokens, 9_000)

    async def test_a_set_is_checked_saved_and_shown_before_and_after(self):
        _, events, seen = await self.design([good_answer()])
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "layouts")
        self.assertNotIn("layoutSet", card["before"])
        self.assertEqual(card["after"]["layoutSet"]["name"], "Thẻ mềm")
        self.assertEqual({**card["after"], "layoutSet": 0, "name": 0}, {**card["before"], "layoutSet": 0, "name": 0})
        # learning's check, then the save with the user's own token, as COZX
        checks = [c for c in self.learning.calls if c[1] == CHECK_URL]
        self.assertEqual(len(checks), 1)
        self.assertEqual(checks[0][2]["spec"]["layoutSet"]["name"], "Thẻ mềm")
        [put] = self.puts(self.learning)
        self.assertEqual((put[2]["source"], put[3]), ("COZX", "Bearer exchanged:token-e1"))
        self.assertEqual(self.learning.version, 1)
        self.assertIn("saved", self.told(seen))

    async def test_a_new_course_set_leaves_the_open_draft_alone_because_scenes_name_slots(self):
        draft = await self.opened()
        before = [(s["layout"], s["layoutBy"]) for s in draft.scenes]
        self.assertEqual(before, [("slot-1", "ai")] * 3)
        _, events, _ = await self.design([good_answer()])
        async with self.sessions() as db:
            stored = await db.get(LessonDraft, draft.id)
            revisions = await AgentDraftAccess(db, self.client, self.editor).service.revisions(self.editor, draft.id)
        self.assertEqual(([(s["layout"], s["layoutBy"]) for s in stored.scenes], stored.version, revisions),
                         (before, draft.version, []))
        self.assertEqual(self.named(events, "artifact"), [])

    # TC-AIS-07-03
    async def test_a_course_on_its_template_gets_no_layout_set(self):
        self.learning.source, self.learning.version = "TEMPLATE", 2
        _, events, seen = await self.design([good_answer()])
        self.assertEqual((self.named(events, "style_changed"), self.puts(self.learning), self.layout_prompts), ([], [], []))
        self.assertIn("PowerPoint template", self.told(seen))

    async def test_a_style_with_a_template_object_is_refused_even_when_the_source_says_otherwise(self):
        self.learning.style = {**DEFAULT, "template": {"templateId": "t1"}}
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, seen = await self.design([good_answer()])
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("PowerPoint template", self.told(seen))

    async def test_learnings_403_on_the_save_is_passed_through_plainly(self):
        self.learning.put_status = 403
        _, events, seen = await self.design([good_answer()])
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager can change the look", self.told(seen))

    # TC-AIS-07-04
    async def test_a_caller_learning_refuses_outright_costs_no_model_call(self):
        self.learning.forbid = True
        _, events, seen = await self.design([good_answer()])
        self.assertEqual((self.named(events, "style_changed"), self.layout_prompts), ([], []))
        self.assertIn("Only the course owner or a manager", self.told(seen))

    # TC-AIS-07-02
    async def test_a_set_that_never_passes_leaves_the_course_as_it_was_and_says_why(self):
        _, events, seen = await self.design([broken_set(), broken_set(), broken_set()])
        self.assertEqual((self.named(events, "style_changed"), self.puts(self.learning)), ([], []))
        self.assertEqual(len(self.layout_prompts), 3)
        note = self.told(seen)
        self.assertIn("keeps the layouts it has", note)
        self.assertIn("overlap", note)

    async def test_learning_refusing_the_set_keeps_the_course_set(self):
        class Strict(type(self.learning)):
            def __call__(self, request):
                if request.url.path == CHECK_URL:
                    return httpx.Response(400, json={"code": "VALIDATION_FAILED", "detail": "layoutSet.title: bad"})
                return super().__call__(request)

        strict = Strict()
        strict.style = self.learning.style
        self.learning = strict
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(strict))
        _, events, seen = await self.design([good_answer()])
        self.assertEqual((self.named(events, "style_changed"), self.puts(strict)), ([], []))
        self.assertIn("did not accept the change", self.told(seen))

    async def prime_set(self):
        self.learning.style = {**DEFAULT, "layoutSet": {**copy.deepcopy(reference("cards")), "id": "cozx-1"}}
        self.learning.version, self.learning.source = 1, "COZX"

    async def test_one_layout_is_revised_and_the_rest_of_the_set_is_kept(self):
        await self.prime_set()
        new = copy.deepcopy(variant_of(reference("cards"), "bullets", 1))
        new["name"] = "Cột thẻ lớn"
        _, events, _ = await self.design([new], tool="revise_course_layout",
                                         args={"kind": "bullets", "variant_id": "cd-stack", "request": "thẻ lớn hơn"})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["kind"], "layouts")
        self.assertEqual(card["before"]["layoutSet"]["variants"]["bullets"][1]["name"], "Thẻ xếp dọc")
        self.assertEqual(card["after"]["layoutSet"]["variants"]["bullets"][1]["name"], "Cột thẻ lớn")
        self.assertEqual(card["after"]["layoutSet"]["id"], "cozx-1")

    async def test_revising_needs_a_set_and_a_variant_of_it(self):
        _, events, seen = await self.design([], tool="revise_course_layout",
                                            args={"kind": "bullets", "variant_id": "cd-stack", "request": "x"})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("default layouts", self.told(seen))
        await self.prime_set()
        _, events, seen = await self.design([], tool="revise_course_layout", key="k2",
                                            args={"kind": "bullets", "variant_id": "nope", "request": "x"})
        self.assertEqual(self.layout_prompts, [])
        self.assertIn("cd-grid, cd-stack, cd-three", self.told(seen))

    async def test_revising_a_template_course_is_refused_and_a_403_is_passed_through(self):
        await self.prime_set()
        self.learning.source = "TEMPLATE"
        _, _, seen = await self.design([], tool="revise_course_layout",
                                       args={"kind": "bullets", "variant_id": "cd-stack", "request": "x"})
        self.assertIn("PowerPoint template", self.told(seen))
        self.learning.source, self.learning.put_status = "COZX", 403
        new = copy.deepcopy(variant_of(reference("cards"), "bullets", 1))
        _, events, seen = await self.design([new], tool="revise_course_layout", key="k2",
                                            args={"kind": "bullets", "variant_id": "cd-stack", "request": "x"})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager", self.told(seen))

    async def test_an_edit_leaves_the_scenes_slots_and_the_set_is_not_read_for_it(self):
        await self.prime_set()
        draft = await self.opened()
        scene = draft.scenes[1]
        steps = [("lesson_draft_edit", {"draft_id": draft.id, "version": draft.version,
                                        "ops": [{"op": "update", "sceneId": scene["id"], "heading": "Đổi tiêu đề"}]}),
                 "Xong."]
        await self.turn(steps)
        async with self.sessions() as db:
            stored = await db.get(LessonDraft, draft.id)
        self.assertEqual([s["layout"] for s in stored.scenes], ["slot-1"] * 3)
        self.assertEqual([c for c in self.learning.calls if c[0] == "GET" and c[1] == STYLE_URL], [])


class CustomPaletteTest(StyleToolsBase):
    OWN = {"bg": "#101820", "ink": "#F2F2F2", "muted": "#A0AAB4", "brand": "#2F80ED", "deep": "#0B2545",
           "soft": "#1C2B3A", "accent": "#F2994A", "accentInk": "#1B1209", "surface": "#16222E", "line": "#243445",
           "codeBg": "#0B1118", "keyword": "#7FB3FF", "string": "#F8D477", "number": "#F88197"}

    async def test_a_palette_of_the_models_own_goes_through_learnings_check_before_it_is_saved(self):
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, _ = await self.turn([("update_course_style", {"changes": {"palette": self.OWN}}), "Xong."])
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["after"]["palette"], {k: v.upper() for k, v in self.OWN.items()})
        order = [(c[0], c[1]) for c in self.learning.calls if c[0] == "PUT" or c[1] == CHECK_URL]
        self.assertEqual(order, [("POST", CHECK_URL), ("PUT", STYLE_URL)])
        check = next(c for c in self.learning.calls if c[1] == CHECK_URL)
        self.assertEqual(check[2]["spec"]["palette"]["brand"], "#2F80ED")
        self.assertEqual(card["after"]["name"], DEFAULT["name"] + " ✓")

    async def test_a_palette_with_a_missing_role_or_a_bad_colour_is_sent_back_by_the_shape(self):
        bad = {k: v for k, v in self.OWN.items() if k != "number"}
        worse = {**self.OWN, "bg": "blue"}
        _, events, seen = await self.turn([("update_course_style", {"changes": {"palette": bad}}),
                                           ("update_course_style", {"changes": {"palette": worse}}),
                                           ("update_course_style", {"changes": {"palette": self.OWN}}), "x"])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        self.assertIn("number", str(seen[1][-1].parts[0].content))

    async def test_a_proposal_can_carry_a_palette_of_its_own_and_every_look_is_checked(self):
        options = [{"palette": self.OWN, "font": "jakarta", "corner": "default", "backdrop": "dots", "mood": "Riêng"},
                   {"palette": "ngan-ha", "tone": "dark", "font": "bevietnam", "corner": "sharp", "backdrop": "grid",
                    "mood": "Tối"},
                   {"palette": "brand", "font": "noto-serif", "corner": "round", "backdrop": "glow", "mood": "Ấm"}]
        _, events, _ = await self.turn([("propose_course_styles", {"options": options}), "x"])
        [card] = self.named(events, "style_options")
        self.assertEqual(card["options"][0]["label"], "Màu riêng")
        self.assertEqual(card["options"][0]["style"]["palette"]["bg"], "#101820")
        self.assertEqual(len([c for c in self.learning.calls if c[1] == CHECK_URL]), 3)

    async def test_a_new_look_keeps_the_courses_layout_set_and_icon_switch(self):
        self.learning.style = {**DEFAULT, "layoutSet": {**reference("cards"), "id": "cozx-1"}, "icons": {"enabled": False}}
        options = [{"palette": "bien-xanh", "mood": "a"},
                   {"palette": "ngan-ha", "backdrop": "grid", "corner": "sharp", "mood": "b"},
                   {"palette": "tim-than", "backdrop": "glow", "corner": "round", "mood": "c"}]
        _, events, _ = await self.turn([("propose_course_styles", {"options": options}), "x"])
        [card] = self.named(events, "style_options")
        self.assertTrue(all(o["style"]["layoutSet"]["id"] == "cozx-1" and o["style"]["icons"] == {"enabled": False}
                            for o in card["options"]))


class IconSwitchTest(StyleToolsBase):
    async def change(self, changes):
        return await self.turn([("update_course_style", {"changes": changes}), "Xong."])

    async def test_icons_off_is_saved_on_the_style_and_undoable_from_the_card(self):
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, _ = await self.change({"icons": False})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["after"]["icons"], {"enabled": False})
        self.assertNotIn("icons", card["before"])
        self.assertEqual({k: v for k, v in card["after"].items() if k != "icons"}, card["before"])

    async def test_icons_on_when_they_already_are_changes_nothing(self):
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, seen = await self.change({"icons": True})
        self.assertEqual((self.named(events, "style_changed"), [c for c in self.learning.calls if c[0] == "PUT"]), ([], []))
        self.assertIn("already looks like that", self.told(seen))

    async def test_icons_back_on_after_off(self):
        self.learning.style = {**DEFAULT, "icons": {"enabled": False}}
        self.learning.version, self.learning.source = 1, "COZX"
        _, events, _ = await self.change({"icons": True})
        self.assertEqual(self.named(events, "style_changed")[0]["after"]["icons"], {"enabled": True})

    async def test_an_editor_the_course_does_not_trust_is_told_plainly(self):
        self.learning.version, self.learning.source, self.learning.put_status = 1, "COZX", 403
        _, events, seen = await self.change({"icons": False})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager", self.told(seen))


class InstructionsTest(unittest.TestCase):
    def test_the_capability_offers_the_layout_tools_only_when_asked_and_not_for_templates(self):
        from app.agent.registry import registry
        from app.capabilities.instructor.lesson_author import LOOK_INSTRUCTIONS

        capability = registry.get("instructor.lesson_author")
        text = LOOK_INSTRUCTIONS
        for expected in ("design_course_layouts", "revise_course_layout", "only when the instructor asks",
                         "PowerPoint template", "owner or a manager", "palette of your own"):
            self.assertIn(expected.lower(), text.lower())
        self.assertTrue({"design_course_layouts", "revise_course_layout"} <= set(capability.toolset.tools))

    def test_new_set_ids_fit_the_contract(self):
        ids = {new_set_id() for _ in range(20)}
        self.assertEqual(len(ids), 20)
        self.assertTrue(all(len(i) <= 36 for i in ids))


if __name__ == "__main__":
    unittest.main()


class CodeRoomTest(unittest.TestCase):
    def test_the_writer_is_told_the_smallest_code_region_the_check_accepts(self):
        from app.lesson_drafts.layout_check import code_room
        from app.lesson_drafts.layout_writer import sample_text

        long_line = [{"kind": "code", "heading": "H", "lines": [], "code": "CREATE INDEX idx_orders_user ON orders (user_id);\nSELECT 1;"}]
        short = [{"kind": "code", "heading": "H", "lines": [], "code": "ls"}]
        self.assertGreater(code_room(long_line)[0], code_room(short)[0])
        cols, rows = code_room(long_line)
        self.assertIn(f"at least {cols} columns and {rows} rows", sample_text(long_line))


class CodeLabelRoomTest(unittest.TestCase):
    def test_a_highlight_label_at_the_end_of_a_line_widens_the_code_region_needed(self):
        from app.lesson_drafts.layout_check import code_room

        plain = {"kind": "code", "heading": "H", "lines": [], "code": "SELECT * FROM orders\nWHERE order_date = '2023-10-27';"}
        labelled = {**plain, "steps": [{"action": "focus", "line": 1, "text": "'2023-10-27'", "label": "giá trị cần khớp với cột", "cue": 0}]}
        self.assertGreater(code_room([labelled])[0], code_room([plain])[0])
