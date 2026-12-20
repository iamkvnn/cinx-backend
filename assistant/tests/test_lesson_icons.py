"""The icon library and icons in scenes (spec ai-lesson-styles, UC-AIS-08, BR-AIS-26..28): packs loaded as data, a
search that ignores accents, a shortlist for the scene writer, and unknown ids dropped wherever a scene is written."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

# first: it silences the pydantic_ai banner
from tests import support  # noqa: F401

from pydantic import ValidationError

from app.lesson_drafts import icons as icon_library
from app.lesson_drafts.beats import compose
from app.lesson_drafts.icons import IconLibrary, drop_unknown, fold, load_dir, shortlist_text
from app.lesson_drafts.schemas import Column, DraftPatch, InsertScene, Scene, SceneContent
from app.lesson_drafts.service import apply_ops
from app.lesson_drafts.writer import Passage, scene_icons, scene_prompt


NODES = [["path", {"d": "M0 0L1 1"}]]


def pack(name: str, icons: list[tuple[str, str, list[str], list[str]]]) -> dict:
    return {"pack": name, "version": 1, "source": {"name": "t", "package": "t", "version": "1", "license": "ISC", "url": "u"},
            "viewBox": 24, "stroke": True,
            "icons": [{"name": n, "group": g, "vi": vi, "en": en, "nodes": NODES} for n, g, vi, en in icons]}


TEST_PACK = pack("t", [
    ("filter", "data", ["lọc", "bộ lọc", "lọc dữ liệu"], ["filter", "funnel"]),
    ("database", "data", ["cơ sở dữ liệu", "kho dữ liệu"], ["database"]),
    ("search", "action", ["tìm kiếm"], ["search", "magnifier"]),
    ("chart-bar", "data", ["biểu đồ cột", "thống kê"], ["bar chart", "statistics"]),
    ("check", "status", ["đúng", "hoàn thành"], ["check", "done"]),
    ("lock", "security", ["khoá", "bảo mật"], ["lock", "security"]),
])


def library_of(*packs: dict) -> IconLibrary:
    with tempfile.TemporaryDirectory() as folder:
        for i, body in enumerate(packs):
            (Path(folder) / f"p{i}.json").write_text(json.dumps(body), encoding="utf-8")
        return load_dir(Path(folder))


class LibraryTest(unittest.TestCase):
    def setUp(self):
        self.lib = library_of(TEST_PACK)

    def test_ids_are_pack_and_name_and_exists_says_which_are_in_the_library(self):
        self.assertTrue(self.lib.exists("t:filter"))
        for bad in ("filter", "t:nope", "other:filter", None, 3):
            self.assertFalse(self.lib.exists(bad))

    def test_search_ignores_accents_and_case_in_both_languages(self):
        for text in ("lọc", "LOC", "Lọc dữ liệu theo điều kiện", "filter the rows", "bộ lọc"):
            with self.subTest(text=text):
                self.assertEqual(self.lib.search(text, 1)[0].id, "t:filter")
        self.assertEqual(self.lib.search("tim kiem", 1)[0].id, "t:search")
        self.assertEqual(fold("Đường Đi Của Dữ Liệu"), "duong di cua du lieu")

    def test_a_longer_tag_in_the_text_beats_a_shorter_one(self):
        self.assertEqual(self.lib.search("cơ sở dữ liệu", 1)[0].id, "t:database")
        # "dữ liệu" alone is in no tag of the database icon as a whole, but "lọc dữ liệu" is a filter tag
        self.assertEqual(self.lib.search("lọc dữ liệu", 1)[0].id, "t:filter")

    def test_nothing_matching_finds_nothing(self):
        self.assertEqual(self.lib.search("xyz qwerty", 3), [])
        self.assertEqual(self.lib.search("", 3), [])

    def test_the_shortlist_gives_every_text_a_candidate_and_stays_within_n(self):
        found = self.lib.shortlist(["lọc dữ liệu", "tìm kiếm trong bảng", "bảo mật", "không có gì"], 24)
        self.assertEqual({i.id for i in found}, {"t:filter", "t:search", "t:lock", "t:database"} & {i.id for i in found})
        self.assertTrue({"t:filter", "t:search", "t:lock"} <= {i.id for i in found})
        self.assertEqual(len(self.lib.shortlist(["lọc", "tìm kiếm", "khoá", "đúng", "thống kê"], 2)), 2)
        self.assertEqual(self.lib.shortlist([], 5), [])
        self.assertIn("- t:filter: lọc / filter", shortlist_text(self.lib.search("lọc", 1)))

    def test_clean_keeps_known_ids_and_nulls_the_rest(self):
        self.assertEqual(self.lib.clean(["t:filter", "t:ghost", None, "x:y"]), ["t:filter", None, None, None])
        self.assertIsNone(self.lib.clean(None))

    # TC-AIS-09-03
    def test_several_packs_and_a_broken_file_do_not_stop_the_library(self):
        other = pack("o", [("star", "x", ["sao"], ["star"])])
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "a.json").write_text(json.dumps(TEST_PACK), encoding="utf-8")
            (Path(folder) / "b.json").write_text(json.dumps(other), encoding="utf-8")
            (Path(folder) / "broken.json").write_text("{not json", encoding="utf-8")
            (Path(folder) / "pack.schema.json").write_text("{}", encoding="utf-8")
            lib = load_dir(Path(folder))
        self.assertTrue(lib.exists("t:filter") and lib.exists("o:star"))
        self.assertEqual(len(lib.icons), len(TEST_PACK["icons"]) + 1)
        # the new pack's icon is found by a writer's text and kept when a scene names it
        self.assertEqual(lib.search("sao", 1)[0].id, "o:star")
        self.assertEqual(lib.clean(["o:star", "o:ghost"]), ["o:star", None])

    def test_a_folder_without_packs_is_an_empty_library(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(load_dir(Path(folder)).icons, {})
        self.assertEqual(load_dir(Path("/nonexistent/icons")).icons, {})

    def test_every_pack_of_the_contract_loads_and_finds_a_filter_icon(self):
        icon_library.library.cache_clear()
        self.addCleanup(icon_library.library.cache_clear)
        files = [p for p in (icon_library.contract_dir() / "icons").glob("*.json") if not p.name.endswith(".schema.json")]
        if not files:
            self.skipTest("no pack generated yet")
        lib = icon_library.library()
        self.assertGreater(len(lib.icons), 50)
        self.assertTrue(any("filter" in i.id or "funnel" in i.id for i in lib.search("lọc", 5)))


class SceneIconsTest(unittest.TestCase):
    def setUp(self):
        self.lib = library_of(TEST_PACK)
        for target in ("app.lesson_drafts.beats.library", "app.lesson_drafts.icons.library",
                       "app.lesson_drafts.writer.library"):
            patcher = patch(target, return_value=self.lib)
            patcher.start()
            self.addCleanup(patcher.stop)

    # TC-AIS-11-01
    def test_the_beats_carry_the_icons_and_an_unknown_id_is_dropped(self):
        part = {"points": [{"line": "Lọc theo cột", "say": "Ta lọc theo cột.", "icon": "t:filter"},
                           {"line": "Tìm kiếm nhanh", "say": "Tìm kiếm nhanh hơn.", "icon": "t:ghost"},
                           {"line": "Không icon", "say": "Không có icon."}]}
        content, _ = compose("bullets", part)
        self.assertEqual(content["icons"], ["t:filter", None, None])
        self.assertEqual(len(content["icons"]), len(content["lines"]))
        content, _ = compose("takeaway", {"points": [{"line": "Một", "say": "Một.", "icon": "bad"}]})
        self.assertIsNone(content["icons"])

    def test_compare_columns_carry_an_icon_only_when_it_is_in_the_library(self):
        part = {"columns": [{"title": "Có", "items": ["a"], "say": "Có chỉ mục thì nhanh.", "icon": "t:check"},
                            {"title": "Không", "items": ["b"], "say": "Không chỉ mục thì chậm.", "icon": "t:ghost"}]}
        content, _ = compose("compare", part)
        self.assertEqual(content["columns"][0]["icon"], "t:check")
        self.assertNotIn("icon", content["columns"][1])

    def test_a_scene_needs_one_icon_per_line_and_a_column_without_an_icon_dumps_without_the_key(self):
        base = {"kind": "bullets", "heading": "H", "lines": ["a", "b"], "narration": "x."}
        self.assertEqual(SceneContent(**base, icons=["t:filter", None]).icons, ["t:filter", None])
        with self.assertRaises(ValidationError):
            SceneContent(**base, icons=["t:filter"])
        self.assertEqual(Column(title="t", items=[]).model_dump(), {"title": "t", "items": []})
        self.assertEqual(Column(title="t", items=[], icon="t:check").model_dump()["icon"], "t:check")

    def test_scene_layout_takes_a_family_a_name_of_its_kind_or_a_set_variant_id(self):
        base = {"kind": "bullets", "heading": "H", "lines": ["a"], "narration": "x."}
        self.assertEqual(SceneContent(**base, layout="spotlight").layout, "spotlight")
        self.assertEqual(SceneContent(**base, layout="cd-grid").layout, "cd-grid")
        with self.assertRaises(ValidationError):
            SceneContent(**base, layout="columns")
        with self.assertRaises(ValidationError):
            SceneContent(**base, layout="Has Spaces")

    def scene(self, **fields):
        return {"id": "s1", "kind": "bullets", "heading": "H", "lines": ["a", "b"], "narration": "x. y.",
                "cues": [0, 1], "origin": "ai", "seconds": 4, "sources": [], **fields}

    def test_an_edit_sets_icons_drops_unknown_ones_and_clears_them_with_new_lines(self):
        patch_ = DraftPatch.model_validate({"version": 1, "ops": [
            {"op": "update", "sceneId": "s1", "icons": ["t:filter", "t:ghost"]}]})
        [scene], _ = apply_ops([self.scene()], patch_.ops, "agent")
        self.assertEqual(scene["icons"], ["t:filter", None])
        rewritten = DraftPatch.model_validate({"version": 2, "ops": [
            {"op": "update", "sceneId": "s1", "lines": ["c", "d"]}]})
        [again], _ = apply_ops([scene], rewritten.ops, "agent")
        self.assertIsNone(again["icons"])

    def test_an_edit_with_no_known_id_leaves_no_icons_and_columns_lose_unknown_icons(self):
        ops = DraftPatch.model_validate({"version": 1, "ops": [
            {"op": "update", "sceneId": "s1", "icons": ["nope", None]}]}).ops
        [scene], _ = apply_ops([self.scene()], ops, "agent")
        self.assertIsNone(scene["icons"])
        compare = self.scene(kind="compare", lines=[], cues=None, columns=[{"title": "a", "items": []},
                                                                           {"title": "b", "items": []}])
        ops = DraftPatch.model_validate({"version": 1, "ops": [
            {"op": "update", "sceneId": "s1", "columns": [{"title": "a", "items": [], "icon": "t:check"},
                                                          {"title": "b", "items": [], "icon": "t:ghost"}]}]}).ops
        [edited], _ = apply_ops([compare], ops, "agent")
        self.assertEqual([c.get("icon") for c in edited["columns"]], ["t:check", None])

    def test_an_inserted_scene_drops_unknown_icons_too(self):
        op = InsertScene(op="insert", index=0, scene=SceneContent(kind="bullets", heading="H", lines=["a"],
                                                                  narration="x.", icons=["t:ghost"]))
        [scene], _ = apply_ops([], [op], "agent")
        self.assertIsNone(scene["icons"])
        self.assertIsInstance(Scene.model_validate(scene), Scene)

    def test_drop_unknown_leaves_a_scene_without_icons_alone(self):
        self.assertEqual(drop_unknown({"kind": "title", "heading": "H"}), {"kind": "title", "heading": "H"})

    def test_the_scene_prompt_offers_a_shortlist_for_bullets_compare_and_takeaway_only(self):
        passages = [Passage("P1", "m", "f.pdf", "[p.1] Bộ lọc dữ liệu dùng điều kiện.")]
        outline = [{"id": "s1", "kind": "bullets", "heading": "Lọc dữ liệu", "seconds": 30},
                   {"id": "s2", "kind": "code", "heading": "Lọc dữ liệu", "seconds": 30}]
        self.assertIn("t:filter", scene_prompt("lọc", "vi", "VIDEO", outline, 0, "", passages))
        self.assertNotIn("t:filter", scene_prompt("lọc", "vi", "VIDEO", outline, 1, "", passages))
        self.assertEqual([i.id for i in scene_icons(outline[0], "lọc", passages)][0], "t:filter")


if __name__ == "__main__":
    unittest.main()
