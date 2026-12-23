"""CozX proposes and changes the course's look (spec ai-lesson-styles, UC-AIS-03, 04; BR-AIS-04, 08, 18): the two
tools of instructor.lesson_author against a mocked learning, their cards, and the nudge after the first video draft."""

import colorsys
import json
import unittest
from unittest.mock import patch

import httpx

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from pydantic_ai.messages import ModelRequest, ToolReturnPart

from app.agent.deps import PageContext
from app.agent.persona import Placement
from app.agent.runtime import CARD_TOOLS, WAITING_CARDS
from app.api.chat import REPLAYED, chat_service
from app.lesson_drafts import style_presets as catalogue
from app.sessions.chat import ChatRequest, ChatService
from app.tools.http import ServiceClient
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.service import AgentDraftAccess, produce_first_draft
from tests.test_lesson_draft_cards import OUTLINE, Base, Learning
from tests.test_lesson_drafts import NARRATION, found, writer


STYLE_URL = "/api/v1/learning/instructor/courses/c1/lesson-style"
CHECK_URL = "/api/v1/learning/instructor/lesson-styles/check"
KIT_URL = "/api/v1/learning/instructor/brand-kit"
DEFAULT = {"version": 1, "family": "A", "name": "Sao Mai Data", "logo": {"light": "brand/logo.png"},
           "palette": catalogue.derive_palette("#0F766E", "#F59E0B", "light"), "font": "jakarta", "corner": 1,
           "backdrop": "dots", "layouts": {"title": "split", "bullets": "list", "code": "wide", "compare": "columns",
                                           "takeaway": "card"}, "template": None}


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "", "data": data})


class StyleLearning(Learning):
    """Learning's course style, the style check and the editor checks of the other drafts tests."""

    def __init__(self):
        self.version, self.source, self.template, self.forbid = 0, "DEFAULT", False, False
        self.style, self.put_status, self.calls = DEFAULT, 200, []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path == KIT_URL:
            templates = [{"id": "t-ready", "status": "READY"}] if self.template else [{"id": "t-new", "status": "READING"}]
            return ok({"displayName": "Sao Mai", "templates": templates, "assets": {}})
        if path in (STYLE_URL, CHECK_URL):
            body = json.loads(request.content) if request.content else None
            self.calls.append((request.method, path, body, request.headers.get("Authorization")))
            if self.forbid or not request.headers.get("Authorization", "").endswith(("token-e1", "token-o1")):
                return httpx.Response(403, json={"code": "FORBIDDEN", "detail": "no"})
            if path == CHECK_URL:
                # learning raises a failing pair; here it only marks that it ran
                spec = body["spec"]
                return ok({**spec, "name": spec["name"] + " ✓"})
            if request.method == "PUT":
                if self.put_status != 200:
                    return httpx.Response(self.put_status, json={"code": "FORBIDDEN", "detail": "owner or manager"})
                self.style, self.version, self.source = body["spec"], self.version + 1, body["source"]
                return ok({"style": self.style, "version": self.version, "source": self.source})
            return ok({"style": self.style, "version": self.version, "source": self.source, "templateId": None,
                       "outdatedLessons": [], "assets": {}})
        return super().__call__(request)


class StyleToolsBase(Base):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        # these tests are about the look tools themselves, so they start already opened
        opened = patch("app.capabilities.instructor.lesson_author.called", return_value=True)
        opened.start()
        self.addCleanup(opened.stop)
        self.learning = StyleLearning()
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(self.learning))
        self.started: list[str] = []

    async def _started(self, draft_id: str) -> None:
        self.started.append(draft_id)

    async def turn(self, steps, message="đổi giao diện", session_id=None, key="k1", approve=None, user=None):
        model, seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=self.client, model_resolver=lambda tier: model)
        original = service._deps

        def deps(db, who, prepared):
            built = original(db, who, prepared)
            built.lesson_drafts._drafts.starter = self._started
            return built

        service._deps = deps
        request = ChatRequest(message=message, placement=Placement.INSTRUCTOR_LESSON_DRAFT, sessionId=session_id,
                              context=PageContext(courseId="c1", lessonId="l1"), approve=approve)
        who = user or self.editor
        async with self.sessions() as db:
            prepared = await service.prepare(db, who, request, key)
        return prepared, [e async for e in service.stream(who, prepared)], seen

    @staticmethod
    def named(events, name):
        return [e["data"] for e in events if e["event"] == name]

    @staticmethod
    def told(seen, step=1):
        """What the model was told by the tools of the step before."""
        results = [p.content for m in seen[step] if isinstance(m, ModelRequest) for p in m.parts
                   if isinstance(p, ToolReturnPart)]
        return str(results[-1]) if results else ""


def option(palette, tone="light", **fields):
    return {"palette": palette, "tone": tone, "font": "jakarta", "corner": "default", "backdrop": "dots",
            "mood": "Gọn gàng", **fields}


THREE = [option("bien-xanh", backdrop="dots"), option("ngan-ha", "dark", font="bevietnam", corner="sharp",
                                                      backdrop="grid", layouts={"bullets": "spotlight"}),
         option("brand", font="noto-serif", corner="round", backdrop="glow")]


class ProposeTest(StyleToolsBase):
    async def test_three_looks_are_checked_by_learning_and_shown_as_a_card_that_ends_the_turn(self):
        _, events, seen = await self.turn([("propose_course_styles", {"options": THREE}), "Never said."])
        [card] = self.named(events, "style_options")
        self.assertEqual(len(card["id"]), 12)
        self.assertEqual([o["label"] for o in card["options"]], ["Biển xanh", "Ngân Hà · tối", "Màu thương hiệu"])
        self.assertEqual({o["mood"] for o in card["options"]}, {"Gọn gàng"})
        first, second, third = (o["style"] for o in card["options"])
        for style in (first, second, third):
            # name and logo of the course's default, version 1 family A, and the check's answer is what is shown
            self.assertEqual((style["version"], style["family"], style["logo"], style["template"]),
                             (1, "A", {"light": "brand/logo.png"}, None))
            self.assertEqual(style["name"], "Sao Mai Data ✓")
        self.assertEqual(first["palette"], catalogue.PRESETS["bien-xanh"].light)
        self.assertEqual(second["palette"], catalogue.PRESETS["ngan-ha"].dark)
        self.assertEqual((second["font"], second["corner"], second["backdrop"]), ("bevietnam", 0.35, "grid"))
        self.assertEqual(second["layouts"], {**DEFAULT["layouts"], "bullets": "spotlight"})
        # the brand look is derived from the course owner's colours in the default style
        self.assertEqual(third["palette"], catalogue.derive_palette(DEFAULT["palette"]["brand"],
                                                                    DEFAULT["palette"]["accent"], "light"))
        self.assertEqual((third["font"], third["corner"]), ("noto-serif", 1.5))
        # the user's own exchanged token, never the original, and one check per look
        checks = [c for c in self.learning.calls if c[1] == CHECK_URL]
        self.assertEqual(len(checks), 3)
        self.assertTrue(all(c[3] == "Bearer exchanged:token-e1" for c in self.learning.calls))
        self.assertEqual(len(seen), 1)
        self.assertEqual(events[-1]["data"]["answer"], "")
        self.assertIn("style_options", REPLAYED)

    async def test_the_card_is_replayed_in_the_history(self):
        prepared, _, _ = await self.turn([("propose_course_styles", {"options": THREE}), "x"])
        from app.api.chat import session_messages

        with patch.object(chat_service, "client", self.client):
            async with self.sessions() as db:
                body = await session_messages(prepared.session_id, db=db, user=self.editor)
        self.assertEqual([e["event"] for e in body["turns"][0]["events"]], ["style_options"])

    # TC-AIS-03-01.1
    async def test_an_owner_with_a_ready_template_gets_it_as_the_third_option(self):
        self.learning.template = True
        _, events, _ = await self.turn([("propose_course_styles", {"options": THREE}), "x"])
        [card] = self.named(events, "style_options")
        self.assertEqual(len(card["options"]), 3)
        self.assertEqual(card["options"][2], {"label": "Theo mẫu của tôi", "mood": "", "style": {"source": "TEMPLATE", "templateId": "t-ready"}})

    async def test_looks_that_do_not_differ_are_sent_back_to_the_model(self):
        same_palette = [option("bien-xanh"), option("bien-xanh", backdrop="grid"), option("ngan-ha", backdrop="glow")]
        same_shape = [option("bien-xanh"), option("ngan-ha"), option("tim-than", backdrop="grid")]
        steps = [("propose_course_styles", {"options": same_palette}), ("propose_course_styles", {"options": same_shape}),
                 ("propose_course_styles", {"options": THREE}), "x"]
        _, events, seen = await self.turn(steps)
        self.assertEqual(len(self.named(events, "style_options")), 1)
        self.assertIn("differ", str(seen[1][-1].parts[0].content))

    async def test_a_look_outside_the_catalogue_is_refused_by_the_shape(self):
        bad = [option("neon"), *THREE[1:]]
        _, events, seen = await self.turn([("propose_course_styles", {"options": bad}),
                                           ("propose_course_styles", {"options": THREE}), "x"])
        self.assertEqual(len(self.named(events, "style_options")), 1)
        self.assertIn("palette", str(seen[1][-1].parts[0].content))

    async def test_a_caller_learning_refuses_is_told_and_no_card_is_shown(self):
        self.learning.forbid = True
        _, events, seen = await self.turn([("propose_course_styles", {"options": THREE}), "Bạn không có quyền."])
        self.assertEqual(self.named(events, "style_options"), [])
        self.assertIn("Only the course owner or a manager", self.told(seen))


class UpdateTest(StyleToolsBase):
    async def test_a_course_on_its_template_is_not_recoloured(self):
        self.learning.source, self.learning.version = "TEMPLATE", 2
        _, events, seen = await self.turn([("update_course_style", {"changes": {"tone": "darker"}}), "Được."])
        self.assertEqual([c for c in self.learning.calls if c[0] == "PUT"], [])
        self.assertIn("PowerPoint template", self.told(seen))

    async def prime(self, **style):
        self.learning.style, self.learning.version, self.learning.source = {**DEFAULT, **style}, 1, "COZX"

    async def change(self, changes, user=None):
        return await self.turn([("update_course_style", {"changes": changes}), "Xong."], user=user)

    async def test_darker_is_the_same_palette_in_the_other_tone(self):
        await self.prime(palette=catalogue.PRESETS["ngan-ha"].light)
        _, events, seen = await self.change({"tone": "darker"})
        [card] = self.named(events, "style_changed")
        self.assertEqual(card["before"]["palette"], catalogue.PRESETS["ngan-ha"].light)
        self.assertEqual(card["after"]["palette"], catalogue.PRESETS["ngan-ha"].dark)
        # nothing else moved
        self.assertEqual({**card["after"], "palette": 0}, {**card["before"], "palette": 0})
        put = [c for c in self.learning.calls if c[0] == "PUT"]
        self.assertEqual((len(put), put[0][2]["source"], put[0][2]["spec"]), (1, "COZX", card["after"]))
        self.assertEqual(put[0][3], "Bearer exchanged:token-e1")
        self.assertEqual(self.learning.version, 2)
        self.assertIn("saved", self.told(seen))

    async def test_font_corner_backdrop_and_layout_changes(self):
        await self.prime(corner=1.0)
        _, events, _ = await self.change({"font": "noto-serif", "corner": "sharper", "backdrop": "glow",
                                          "layouts": {"bullets": "spotlight", "code": "beside"}})
        [card] = self.named(events, "style_changed")
        after = card["after"]
        self.assertEqual((after["font"], after["corner"], after["backdrop"]), ("noto-serif", 0.35, "glow"))
        self.assertEqual(after["layouts"], {**DEFAULT["layouts"], "bullets": "spotlight", "code": "beside"})
        self.assertEqual((after["name"], after["logo"]), (DEFAULT["name"], DEFAULT["logo"]))

    async def test_a_named_palette_keeps_the_tone_and_brand_colours_stay_while_custom(self):
        dark = catalogue.derive_palette("#123456", "#ABCDEF", "dark")
        await self.prime(palette=dark)
        _, events, _ = await self.change({"palette": "tim-than"})
        self.assertEqual(self.named(events, "style_changed")[0]["after"]["palette"], catalogue.PRESETS["tim-than"].dark)
        await self.prime(palette=dark)
        _, events, _ = await self.change({"tone": "lighter"})
        light = self.named(events, "style_changed")[0]["after"]["palette"]
        self.assertEqual(catalogue.tone_of(light), "light")

    async def test_the_brand_palette_cannot_be_rebuilt_once_a_preset_replaced_it(self):
        await self.prime(palette=catalogue.PRESETS["ngan-ha"].light)
        _, events, seen = await self.change({"palette": "brand"})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("pick a palette from the catalogue", self.told(seen))

    async def test_a_change_that_changes_nothing_is_not_saved(self):
        await self.prime()
        _, events, seen = await self.change({"font": "jakarta"})
        self.assertEqual((self.named(events, "style_changed"), [c for c in self.learning.calls if c[0] == "PUT"]),
                         ([], []))
        self.assertIn("already looks like that", self.told(seen))

    async def test_an_editor_is_told_plainly_that_only_the_owner_or_a_manager_may_change_the_look(self):
        await self.prime()
        self.learning.put_status = 403
        _, events, seen = await self.change({"font": "noto-serif"})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("Only the course owner or a manager can change the look", self.told(seen))

    async def test_a_course_under_review_is_reported_not_retried(self):
        await self.prime()
        self.learning.put_status = 409
        _, events, seen = await self.change({"font": "noto-serif"})
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("did not accept the change", self.told(seen))

    # TC-AIS-04-02
    async def test_a_font_outside_the_catalogue_is_refused_by_the_shape(self):
        await self.prime()
        _, events, seen = await self.turn([("update_course_style", {"changes": {"font": "comic-sans"}}),
                                           ("update_course_style", {"changes": {"font": "noto-sans"}}), "x"])
        self.assertEqual(len(self.named(events, "style_changed")), 1)
        refusal = str(seen[1][-1].parts[0].content)
        # the refusal names the font and lists the catalogue, so the model can offer the nearest one
        self.assertIn("font", refusal)
        self.assertIn("noto-serif", refusal)

    async def test_an_empty_change_is_sent_back(self):
        await self.prime()
        _, events, seen = await self.turn([("update_course_style", {"changes": {}}), "Bạn muốn đổi gì?"])
        self.assertEqual(self.named(events, "style_changed"), [])
        self.assertIn("at least one change", str(seen[1][-1].parts[0].content))


class NudgeTest(StyleToolsBase):
    async def approved_start(self, key="k2"):
        prepared, events, _ = await self.turn([("propose_scene_outline", OUTLINE), "Bạn xem dàn ý nhé."])
        [outline] = self.named(events, "outline")
        steps = [("lesson_draft_start", {"outline_id": outline["id"], "language": "vi"}), "Mình đang viết."]
        return await self.turn(steps, message="Duyệt", session_id=prepared.session_id, key=key, approve=outline["id"])

    async def test_the_first_video_draft_of_a_course_with_no_look_asks_for_a_proposal(self):
        _, events, seen = await self.approved_start()
        note = self.told(seen)
        self.assertIn("propose_course_styles", note)
        self.assertIn("goes on meanwhile", note)
        # the draft is already running: the proposal never blocks it
        self.assertEqual(len(self.started), 1)
        self.assertEqual(self.named(events, "artifact")[0]["status"], "DRAFTING")

    async def test_no_nudge_once_a_look_was_chosen(self):
        self.learning.version, self.learning.source = 2, "COZX"
        _, _, seen = await self.approved_start()
        self.assertIn("being written in the background", self.told(seen))
        self.assertNotIn("propose_course_styles", self.told(seen))
        self.assertEqual(len(self.started), 1)

    async def test_no_nudge_when_learning_does_not_answer(self):
        class Silent(StyleLearning):
            def __call__(self, request):
                if request.url.path == STYLE_URL:
                    return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no"})
                return super().__call__(request)

        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(Silent()))
        _, _, seen = await self.approved_start()
        self.assertIn("being written in the background", self.told(seen))
        self.assertNotIn("propose_course_styles", self.told(seen))
        self.assertEqual(len(self.started), 1)


class StoredSceneTest(StyleToolsBase):
    async def test_a_written_draft_stores_cues_and_layouts_on_every_scene(self):
        prepared, events, _ = await self.turn([("propose_scene_outline", OUTLINE), "Bạn xem dàn ý nhé."])
        [outline] = self.named(events, "outline")
        await self.turn([("lesson_draft_start", {"outline_id": outline["id"]}), "Mình đang viết."], message="Duyệt",
                        session_id=prepared.session_id, key="k2", approve=outline["id"])
        [draft_id] = self.started
        answers = [{"subtitle": "Cho người mới", "intro": NARRATION, "citations": []},
                   {"intro": "Mở đầu.", "points": [{"line": "Cột đứng đầu", "say": NARRATION},
                                                   {"line": "Danh bạ theo họ", "say": NARRATION}], "citations": []},
                   {"points": [{"line": "Cột luôn lọc", "say": NARRATION}], "citations": []}]
        model, _ = writer(answers)
        self.assertEqual(await produce_first_draft(self.sessions, draft_id, lambda: model, await found([])), "open")
        async with self.sessions() as db:
            scenes = (await db.get(LessonDraft, draft_id)).scenes
        # each line on the first sentence of its own words, after the intro
        self.assertEqual([s["cues"] for s in scenes], [[0], [1, 2], [0]])
        # no slot picked by the model: the fallback is slot-1 for every scene (BR-AIS-30)
        self.assertEqual([(s["layout"], s["layoutBy"]) for s in scenes], [("slot-1", "ai")] * 3)
        self.assertTrue(all(s["steps"] is None for s in scenes))

    async def test_the_course_counts_its_video_drafts(self):
        await self.opened()
        async with self.sessions() as db:
            access = AgentDraftAccess(db, self.client, self.editor)
            self.assertEqual((await access.video_draft_count("c1"), await access.video_draft_count("c2")), (1, 0))


class CatalogueTest(unittest.TestCase):
    def test_every_preset_passes_learnings_pairs_in_both_tones(self):
        self.assertGreaterEqual(len(catalogue.PRESETS), 10)
        for preset in catalogue.PRESETS.values():
            for tone in catalogue.TONES:
                palette = getattr(preset, tone)
                with self.subTest(preset=preset.id, tone=tone):
                    self.assertEqual(set(palette), set(catalogue.PALETTE_KEYS))
                    self.assertEqual(catalogue.tone_of(palette), tone)
                    # the pairs learning's LessonStyleChecker requires, so its check changes none of a preset's colours
                    pairs = [("ink", "bg", 4.5), ("ink", "surface", 4.5), ("ink", "soft", 4.5), ("muted", "bg", 4.5),
                             ("muted", "surface", 4.5), ("muted", "soft", 4.5), ("#FFFFFF", "brand", 3),
                             ("#FFFFFF", "deep", 4.5), ("brand", "bg", 3), ("brand", "surface", 4.5),
                             ("brand", "soft", 4.5), ("accentInk", "accent", 4.5), ("#E8EEF0", "codeBg", 4.5),
                             ("keyword", "codeBg", 4.5), ("string", "codeBg", 4.5), ("number", "codeBg", 4.5)]
                    if tone == "light":
                        pairs.append(("deep", "soft", 4.5))
                    for a, b, minimum in pairs:
                        ratio = catalogue.contrast(palette.get(a, a), palette.get(b, b))
                        self.assertGreaterEqual(ratio, minimum, f"{a} on {b}: {ratio:.2f}")

    def test_the_presets_are_varied_and_a_brand_palette_reads_in_both_tones(self):
        brands = {p.light["brand"] for p in catalogue.PRESETS.values()}
        self.assertEqual(len(brands), len(catalogue.PRESETS))
        for tone in catalogue.TONES:
            palette = catalogue.derive_palette("#E11D48", None, tone)
            self.assertGreaterEqual(catalogue.contrast(palette["ink"], palette["bg"]), 4.5)

    def test_a_derived_palette_never_makes_learning_move_a_dark_card(self):
        # the pairs learning's LessonStyleChecker holds the brand and the cards to; failing one, it moves a background
        for hue in range(0, 360, 15):
            for tone in catalogue.TONES:
                red, green, blue = colorsys.hls_to_rgb(hue / 360, 0.4, 0.8)
                p = catalogue.derive_palette(f"#{round(red * 255):02X}{round(green * 255):02X}{round(blue * 255):02X}",
                                             None, tone)
                pairs = [("ink", "surface", 4.5), ("muted", "surface", 4.5), ("brand", "surface", 4.5),
                         ("brand", "bg", 3.0), ("ink", "soft", 4.5)]
                if tone == "dark":
                    pairs.append(("brand", "soft", 4.5))
                for fg, bg, floor in pairs:
                    self.assertGreaterEqual(catalogue.contrast(p[fg], p[bg]), floor, (hue, tone, fg, bg))
                self.assertGreaterEqual(catalogue.contrast("#FFFFFF", p["brand"]), 3.0, (hue, tone))

    def test_the_cards_are_registered_and_the_proposal_waits_for_the_instructor(self):
        self.assertTrue({"propose_course_styles", "update_course_style"} <= CARD_TOOLS)
        self.assertIn("propose_course_styles", WAITING_CARDS)
        self.assertNotIn("update_course_style", WAITING_CARDS)
        self.assertTrue({"style_options", "style_changed"} <= REPLAYED)

    def test_the_prompt_lists_the_catalogue_and_the_two_occasions(self):
        from app.capabilities.instructor.lesson_author import LOOK_INSTRUCTIONS as text

        for word in ("bien-xanh", "noto-serif", "sharp", "spotlight", "Never change the look on your own",
                     "say so and offer the nearest one"):
            self.assertIn(word, text)


if __name__ == "__main__":
    unittest.main()
