"""CozX in the lesson workspace: reads and edits the open lesson draft at the instructor's request (UC-AIC-02).

The first draft is written by a background job (app/lesson_drafts/). Unlike every other tool, the edit tool writes
without an approval card: the draft is assistant's own working copy, never lesson content, each change keeps the
scenes it replaced as a revision, and the changed scenes carry the agent mark. Learning receives a draft only when
an author exports and attaches it (BR-AIC-01).
"""

import re
import uuid
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, TypeAdapter, ValidationError
from pydantic_ai import FunctionToolset, ModelRetry, RunContext, Tool, ToolReturn
from pydantic_ai.models import Model
from pydantic_ai.tools import ToolDefinition

from app.actions.types import change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.turns import called
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.instructor.common import course_on_screen, learning_get_draft_curriculum, materials_search
from app.capabilities.instructor.lesson_content import learning_read_lesson
from app.core.config import settings
from app.core.problem import ProblemDetailException
from app.lesson_drafts import style_presets as catalogue
from app.lesson_drafts.art_direction import (MAX_OTHER_COURSES, ArtDirectionDraft, CardId, CodeId, FrameId, HeadingId,
                                             ListId, components_text, design_art_direction, draw_motif)
from app.lesson_drafts.contract import load_json
from app.lesson_drafts.beats import compose
from app.lesson_drafts.illustrations import draw
from app.lesson_drafts.layout_writer import design_page, design_set, revise_variant
from app.lesson_drafts.layouts import applicable, hints_of, settle_slot, slot_of
from app.lesson_drafts.schemas import SceneOp, UpdateScene
from app.lesson_drafts.service import LESSON_AUTHOR_CAPABILITY, artifact_event, course_for_editor, unsourced
from app.tools.http import LEARNING, ToolHttpError


OPS = TypeAdapter(list[SceneOp])


def _lesson_on_screen(ctx: RunContext[AgentDeps]) -> str:
    lesson_id = ctx.deps.context.lessonId
    if not lesson_id:
        raise ModelRetry("No lesson on screen. For a first draft, find the lesson with learning_get_draft_curriculum and "
                         "pass its lesson_id to propose_scene_outline; to edit a draft, ask the instructor to open the lesson.")
    return lesson_id


async def lesson_draft_read(ctx: RunContext[AgentDeps]) -> dict[str, Any] | ToolReturn:
    """The AI draft of the lesson on screen: its version and its scenes in order, each with id, kind, on-screen text,
    narration and sources. Read it before every edit: the instructor may have changed it since."""
    course_id, lesson_id = course_on_screen(ctx), _lesson_on_screen(ctx)
    if ctx.deps.lesson_drafts is None:
        return {"available": False}
    draft = await ctx.deps.lesson_drafts.read(course_id, lesson_id)
    if draft is None:
        return {"found": False, "note": "This lesson has no AI draft yet. To write one: ask what is open, show the "
                                        "scenes with propose_scene_outline, and after the instructor approves call "
                                        "lesson_draft_start."}
    scenes = [{"n": i + 1, "id": s["id"], "kind": s["kind"], "heading": s["heading"], "lines": s.get("lines") or [],
               "code": s.get("code"), "columns": s.get("columns"), "narration": s.get("narration", ""),
               "layout": s.get("layout"), "label": s.get("label"), "hasPage": bool(s.get("page")),
               "hasIllustration": bool(s.get("illustration")),
               "seconds": s.get("seconds"), "origin": s.get("origin"),
               "sources": [f"{x['file']} {x['locator']}" for x in s.get("sources") or []]}
              for i, s in enumerate(draft["scenes"])]
    found = {"found": True, "draftId": draft["id"], "version": draft["version"], "status": draft["status"],
             "language": draft["language"], "lessonLayouts": _set_label(draft.get("layoutSet")), "scenes": scenes,
             "unsourced": [s["id"] for s in draft["scenes"] if unsourced(s)]}
    if draft["status"] == "FAILED":
        found["failed"] = {"error": draft.get("error"), "reason": draft.get("reason"),
                           "note": "The first draft failed and nothing is running. Say so, with the reason; the "
                                   "instructor can write it again from the draft's card."}
    # the artifact card follows the draft: the same draftId redraws it
    return ToolReturn(return_value=found, metadata={"events": [("artifact", artifact_event(draft))]})


def _set_label(layout_set: dict[str, Any] | None) -> str | None:
    return f"{layout_set.get('name')} ({layout_set.get('id')})" if layout_set else None


def _start_refused(exc: ProblemDetailException) -> dict[str, Any]:
    """What the model is told when a draft cannot start; raises what the client must see itself."""
    if exc.code == "CREDITS_RESERVED":
        return {"started": False, "note": "Credits are temporarily held by another operation. Ask the instructor "
                                          "to retry after it finishes."}
    if exc.status == 409 and exc.code == "CONFLICT":
        return {"started": False, "note": "This lesson already has an AI draft: read it with lesson_draft_read "
                                          "and edit it, or ask the instructor to delete it first."}
    if exc.code == "QUOTA_EXCEEDED" and exc.resets_at:
        # The credit pool belongs to the course owner, not necessarily the editor.
        raise ProblemDetailException(429, "DRAFT_CREDITS_EXHAUSTED", exc.detail, resets_at=exc.resets_at) from exc
    if exc.status in (400, 403, 404, 429):
        return {"started": False, "note": f"The draft could not be started: {exc.detail}. Tell the instructor."}
    raise exc


async def lesson_draft_start(ctx: RunContext[AgentDeps], outline_id: str,
                             language: Literal["vi", "en"] | None = None) -> dict[str, Any] | ToolReturn:
    """Start writing the lesson's first draft from a scene outline the instructor approved. The draft is written in
    the background, scene by scene; its card shows the progress. Call it once, after the instructor's approval.

    Args:
        outline_id: The id of the outline from propose_scene_outline that the instructor approved.
        language: Requested lesson content language for an older outline without one. Never infer it from approval text.
    """
    course_id = course_on_screen(ctx)
    if ctx.deps.lesson_drafts is None or ctx.deps.shown_outline is None:
        return {"available": False}
    outline = await ctx.deps.shown_outline(outline_id)
    if outline is None:
        # enforced here, not only asked of the model: nothing is written before the instructor answered the outline
        return {"started": False, "note": "That outline is not approved: show it with propose_scene_outline, then stop "
                                          "and wait. Start the draft only after the instructor approves it."}
    # the outline names its lesson, which need not be the one on screen when it is approved
    lesson_id = outline.get("lessonId") or _lesson_on_screen(ctx)
    # the background job holds no token: what it needs of the course's layout set to pick a page per scene goes with it
    hints = await _course_layout_hints(ctx, course_id)
    try:
        language = outline.get("lessonLanguage") or language or ctx.deps.reply_language
        items = outline["items"]
        if outline.get("materialsOnly"):
            items = [dict(item, materialsOnly=True) for item in items]
        draft = await ctx.deps.lesson_drafts.start(course_id, lesson_id, outline["title"], language, items,
                                                   hints)
    except ProblemDetailException as exc:
        return _start_refused(exc)
    started = {"started": True, "draftId": draft["id"], "status": draft["status"], "scenes": len(draft["scenes"]),
               "note": "The draft is being written in the background and its card shows the progress. Write one short "
                       "sentence and stop; do not read or edit the draft until the instructor asks."}
    if await _course_has_no_look(ctx, course_id, draft):
        # the draft is already running: the proposal never holds it up (BR-AIS-08)
        started["note"] = ("The draft is being written in the background and its card shows the progress. This course "
                           "has no look chosen yet: write one short sentence, then call propose_course_styles once "
                           "to offer three looks. The draft goes on meanwhile.")
    return ToolReturn(return_value=started, metadata={"events": [("artifact", artifact_event(draft))]})


async def lesson_draft_edit(ctx: RunContext[AgentDeps], draft_id: str, version: int,
                            ops: list[dict[str, Any]], summary: str | None = None) -> dict[str, Any] | ToolReturn:
    """Change the draft's scenes. The instructor sees the change at once and can undo it, so make only what they asked.

    Args:
        draft_id: The draftId from lesson_draft_read.
        version: The version from lesson_draft_read; a stale one is refused, then read again.
        ops: In order, each one of: {"op": "update", "sceneId", and any of kind, heading, lines, code, columns,
            narration, layout, label, illustration, page, icons}; {"op": "insert", "index" (0-based position), "scene":
            {kind, heading, lines, code, columns, narration}}; {"op": "delete", "sceneId"}; {"op": "move", "sceneId",
            "index"}. A layout is `slot-N` (the N-th page variant of the scene's kind in the layout set that applies, 1
            to 6) or a variant id of the course's own set: set it only when the instructor asks for one. `label` is a
            tag of at most 24 characters or null. `"illustration": null` removes the scene's illustration and `"page":
            null` its own page (draw them with draw_scene_illustration and design_scene_page, never by hand).
            `icons` is one icon id `pack:name` or null per line, and a column may have `icon`;
            use only ids the library has, an unknown one is dropped. To rewrite what a
            scene shows and says, send `beats` in place of lines, narration (and code, columns), so each line comes
            with the words spoken as it appears: bullets and takeaway {"intro", "points": [{"line", "say", "icon"}],
            "outro"}; title {"subtitle", "intro"}; compare {"intro", "columns": [{"title", "items", "say", "icon"}],
            "outro"}; code {"intro", "notice": {"line", "say"}, "code", "walk": [{"to_line", "say"}], "focus":
            [{"line", "text", "label", "say"}], "outro"}. Never send cues or steps: they come from the beats, and
            are kept or redone for you otherwise.
    """
    if ctx.deps.lesson_drafts is None:
        return {"available": False}
    wording: list[str] = []
    if any("beats" in op or "beats" in (op.get("scene") or {}) for op in ops if isinstance(op, dict)):
        draft_now = await ctx.deps.lesson_drafts.read(course_on_screen(ctx), _lesson_on_screen(ctx))
        kinds = {s["id"]: s["kind"] for s in (draft_now or {}).get("scenes") or []}
        ops, wording = _from_beats(ops, kinds)
    try:
        parsed = OPS.validate_python(ops)
    except ValidationError as exc:
        raise ModelRetry(f"The ops do not fit the shape: {exc.errors()[0]['msg']}") from exc
    if not parsed:
        raise ModelRetry("Give at least one op.")
    try:
        draft, touched = await ctx.deps.lesson_drafts.edit(draft_id, version, parsed)
    except ProblemDetailException as exc:
        if exc.status == 409:
            return {"error": "CONFLICT: the draft changed. Call lesson_draft_read and apply the request again."}
        if exc.status in (400, 404):
            raise ModelRetry(exc.detail) from exc
        raise
    scenes = draft.pop("sceneChanges", [])
    card = {"draftId": draft["id"], "version": draft["version"], "summary": (summary or "").strip()[:200]
            or _counted(scenes), "scenes": scenes}
    saved = {"status": "SAVED", "version": draft["version"], "sceneCount": len(draft["scenes"]),
             "note": "Tell the instructor in one or two sentences which scenes changed; they are marked in the list."
                     + (" Some words do not say their line yet (see check): fix them with another edit." if wording else ""),
             **({"check": wording[:6]} if wording else {}),
             "changed": [change("lesson_draft", draft["id"], "updated", touched)]}
    return ToolReturn(return_value=saved, metadata={"events": [("draft_change", card),
                                                               ("artifact", artifact_event(draft))]})


def _from_beats(ops: list[Any], kinds: dict[str, str]) -> tuple[list[Any], list[str]]:
    """Ops whose `beats` are composed into lines, narration, cues and steps (BR-AIS-15), and what is worded off."""
    out: list[Any] = []
    wording: list[str] = []
    for op in ops:
        if not isinstance(op, dict):
            out.append(op)
            continue
        target = dict(op["scene"]) if op.get("op") == "insert" and isinstance(op.get("scene"), dict) else dict(op)
        beats = target.pop("beats", None)
        kind = target.get("kind") or kinds.get(str(op.get("sceneId")))
        if isinstance(beats, dict) and kind:
            content, off = compose(kind, beats)
            wording += [f"{op.get('sceneId') or 'new scene'}: {w}" for w in off]
            target.update({k: v for k, v in content.items() if v is not None or k in ("cues", "steps", "icons")})
            if kind != "code":
                target.pop("code", None)
        out.append({**op, "scene": target} if op.get("op") == "insert" else target)
    return out, wording


STYLE_PATH = "/api/v1/learning/instructor/courses/{}/lesson-style"
CHECK_PATH = "/api/v1/learning/instructor/lesson-styles/check"
# the caller's own brand kit: its templates are the course owner's when the caller owns the course
KIT_PATH = "/api/v1/learning/instructor/brand-kit"
TEMPLATE_LABEL = "Theo mẫu của tôi"
PaletteId = Literal[tuple([*catalogue.PRESETS, catalogue.BRAND])]  # type: ignore[valid-type]
FontId = Literal[catalogue.FONTS]  # type: ignore[valid-type]
BackdropId = Literal[catalogue.BACKDROPS]  # type: ignore[valid-type]


HexColour = Annotated[str, Field(pattern=r"^#[0-9A-Fa-f]{6}$")]


class OwnPalette(BaseModel):
    """A palette the model mixes itself (BR-AIS-20): every role as #RRGGBB. Learning's check raises hard-to-read pairs."""

    model_config = ConfigDict(extra="forbid")

    bg: HexColour = Field(description="Page background.")
    ink: HexColour = Field(description="Main text on bg and surface.")
    muted: HexColour = Field(description="Secondary text on bg and surface.")
    brand: HexColour = Field(description="Headings and marks; white text sits on it.")
    deep: HexColour = Field(description="The closing card's background; white text sits on it.")
    soft: HexColour = Field(description="Tinted chips behind ink-coloured text.")
    accent: HexColour = Field(description="The current item, underlines, code highlight.")
    accentInk: HexColour = Field(description="Text on accent.")
    surface: HexColour = Field(description="Cards.")
    line: HexColour = Field(description="Borders and the progress track.")
    codeBg: HexColour = Field(description="Code block; light text sits on it.")
    keyword: HexColour = Field(description="Code keywords on codeBg.")
    string: HexColour = Field(description="Code strings on codeBg.")
    number: HexColour = Field(description="Code numbers on codeBg.")

    def colours(self) -> dict[str, str]:
        return {key: getattr(self, key).upper() for key in catalogue.PALETTE_KEYS}


class StyleLayouts(BaseModel):
    """The variant each kind of scene uses; a kind left out keeps its first variant (or the course's current one)."""

    title: Literal["split", "centred"] | None = None
    bullets: Literal["list", "spotlight"] | None = None
    code: Literal["wide", "beside"] | None = None
    compare: Literal["columns", "table"] | None = None
    takeaway: Literal["card", "tiles"] | None = None

    def chosen(self) -> dict[str, str]:
        return {kind: value for kind, value in self.model_dump().items() if value}


def _frames_without_progress() -> list[str]:
    return [f["id"] for f in load_json("components.json")["frame"]["styles"] if f.get("progress") == "none"]


class ComponentChanges(BaseModel):
    """A new style for any of the page parts (UC-AIS-11), ids from the library in the instructions; a part left out keeps
    its style."""

    model_config = ConfigDict(extra="forbid")

    frame: FrameId | None = Field(default=None, description=(
        "The page frame. To remove the progress bar pick a frame whose progress is none (" +
        ", ".join(_frames_without_progress()) + ")."))
    code: CodeId | None = Field(default=None, description="The code block, for example terminal.")
    card: CardId | None = None
    list: ListId | None = Field(default=None, description="List markers.")
    heading: HeadingId | None = Field(default=None, description="The heading's accent.")

    def chosen(self) -> dict[str, str]:
        return {part: value for part, value in self.model_dump().items() if value}


class StyleChoice(BaseModel):
    palette: PaletteId | OwnPalette = Field(description="A palette id from the catalogue, or brand, or a palette of "
                                                        "your own with all 14 roles.")
    tone: Literal["light", "dark"] = "light"
    font: FontId = "jakarta"
    corner: Literal["sharp", "default", "round"] = "default"
    backdrop: BackdropId = "dots"
    layouts: StyleLayouts = Field(default_factory=StyleLayouts)
    mood: str = Field(min_length=1, max_length=120, description="One line in the instructor's language: the feel of it.")


class StyleChanges(BaseModel):
    palette: PaletteId | OwnPalette | None = Field(
        default=None, description="Another palette id from the catalogue, or a palette of your own with all 14 roles.")
    tone: Literal["light", "dark", "darker", "lighter"] | None = Field(
        default=None, description="darker or lighter: the same palette in the other tone.")
    font: FontId | None = None
    corner: Literal["sharp", "default", "round", "sharper", "rounder"] | None = Field(
        default=None, description="sharper or rounder: one step from the current corners.")
    backdrop: BackdropId | None = None
    layouts: StyleLayouts | None = None
    icons: bool | None = Field(default=None, description="false turns the icons on lines off for the whole course, "
                                                         "true turns them on again.")
    components: ComponentChanges | None = Field(
        default=None, description="Another style for a page part (frame, code block, cards, list markers, heading "
                                  "accent); only in a call of its own, and only for a course with an art direction.")


def _refusal(exc: ToolHttpError) -> str:
    if exc.status == 403:
        return ("Only the course owner or a manager can change the look of a course. Tell the instructor so plainly; "
                "do not try again.")
    if exc.status == 404:
        return "The course or its look was not found, or the instructor has no access to it. Say so."
    if exc.retryable:
        return exc.for_model()
    return f"Learning did not accept the change: {exc.detail}. Tell the instructor."


def _spec_of(body: Any) -> dict[str, Any] | None:
    """The LessonStyle in a learning answer: the spec itself, or wrapped as `style` or `spec`."""
    if not isinstance(body, dict):
        return None
    inner = body.get("style") or body.get("spec")
    spec = inner if isinstance(inner, dict) else body
    return spec if isinstance(spec.get("palette"), dict) else None


async def _ready_template(ctx: RunContext[AgentDeps]) -> str | None:
    """The id of a READY PowerPoint template in the caller's brand kit, or None (also when the kit cannot be read)."""
    try:
        kit = await ctx.deps.client.request(LEARNING, "GET", KIT_PATH, ctx.deps.user.token)
    except ToolHttpError:
        return None
    templates = kit.get("templates") if isinstance(kit, dict) else None
    return next((t["id"] for t in templates or [] if isinstance(t, dict) and t.get("status") == "READY" and t.get("id")), None)


async def _read_style(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any]:
    body = await ctx.deps.client.request(LEARNING, "GET", STYLE_PATH.format(course_id), ctx.deps.user.token)
    spec = _spec_of(body)
    if spec is None:
        raise ToolHttpError(502, "UPSTREAM_REJECTED", "learning sent no style", True)
    version = int((body.get("version") if isinstance(body, dict) else 0) or 0)
    source = body.get("source") if isinstance(body, dict) and body.get("source") else ("DEFAULT" if version == 0 else None)
    return {"style": spec, "version": version, "source": source}


async def _course_has_no_look(ctx: RunContext[AgentDeps], course_id: str, draft: dict[str, Any]) -> bool:
    """The first video draft of a course whose look was never chosen (BR-AIS-08); any doubt means no nudge."""
    count = getattr(ctx.deps.lesson_drafts, "video_draft_count", None)
    if draft.get("lessonType") != "VIDEO" or count is None or await count(course_id) != 1:
        return False
    try:
        current = await _read_style(ctx, course_id)
    except ToolHttpError:
        return False
    return current["version"] == 0 and current["source"] in (None, "DEFAULT")


def _differ(a: StyleChoice, b: StyleChoice) -> bool:
    return a.palette != b.palette and (a.backdrop != b.backdrop or a.corner != b.corner)


def _label(choice: StyleChoice) -> str:
    name = ("Màu riêng" if isinstance(choice.palette, OwnPalette) else
            "Màu thương hiệu" if choice.palette == catalogue.BRAND else catalogue.PRESETS[choice.palette].label)
    return f"{name} · tối" if choice.tone == "dark" else name


async def propose_course_styles(
        ctx: RunContext[AgentDeps],
        options: Annotated[list[StyleChoice], Field(min_length=3, max_length=3)]) -> dict[str, Any] | ToolReturn:
    """Show the instructor three different looks for the course's lessons to pick from. Use it only when a tool result
    tells you the course has no look yet, or when the instructor asks to see other looks. Then stop and wait. The card
    saves the look the instructor picks before their next message arrives: a reply like "I chose the look X" means it is
    already applied, so confirm it in one sentence and call nothing; never say the course "already had" it.

    Args:
        options: Exactly three, chosen only from the catalogue in your instructions. Any two differ in the palette and
            in the backdrop or the corners. When the course owner has a PowerPoint template, the third is replaced by
            the owner's template.
    """
    course_id = course_on_screen(ctx)
    for i, one in enumerate(options):
        for other in options[i + 1:]:
            if not _differ(one, other):
                raise ModelRetry("The three looks must differ clearly: a different palette in each, and a different "
                                 "backdrop or corners between any two. Change them and call again.")
    try:
        current = await _read_style(ctx, course_id)
        base, owner = current["style"], current["style"]["palette"]
        cards = []
        for choice in options:
            palette = (choice.palette.colours() if isinstance(choice.palette, OwnPalette)
                       else catalogue.palette_for(choice.palette, choice.tone, owner))
            spec = catalogue.build_style(base, palette=palette, font=choice.font,
                                         corner=catalogue.CORNERS[choice.corner], backdrop=choice.backdrop,
                                         layouts=choice.layouts.chosen())
            # learning raises every colour pair to AA, so a look that fails is never shown
            checked = _spec_of(await ctx.deps.client.request(LEARNING, "POST", CHECK_PATH, ctx.deps.user.token,
                                                             json={"spec": spec}))
            cards.append({"label": _label(choice), "mood": choice.mood, "style": checked or spec})
    except ToolHttpError as exc:
        return {"proposed": False, "note": _refusal(exc)}
    template_id = await _ready_template(ctx)
    if template_id:
        # the web saves this choice as {source: TEMPLATE, templateId}; learning copies the template's layouts
        cards[-1] = {"label": TEMPLATE_LABEL, "mood": "", "style": {"source": "TEMPLATE", "templateId": template_id}}
    data = {"id": uuid.uuid4().hex[:12], "options": cards}
    ctx.deps.waiting = True
    return ToolReturn(return_value="The three looks are on screen. Your turn ends here: the instructor picks one or "
                                   f"skips. Card id: {data['id']}.", metadata={"events": [("style_options", data)]})


_CORNER_STEPS = ("sharp", "default", "round")
NO_ART_FOR_PARTS = ("This course has no art direction yet, and the styles of the page parts are stored in it, so nothing "
                    "was changed. Tell the instructor and offer design_course_art: it writes an idea for the course and "
                    "picks every part's style with it; after that this one part can be changed.")


def _restyled(current: dict[str, Any], changes: StyleChanges) -> tuple[dict[str, Any], str | None]:
    """The style with the changes applied (a copy), or None and what could not be done."""
    after = {**current, "palette": dict(current["palette"]), "layouts": dict(current["layouts"])}
    palette = current["palette"]
    here = catalogue.tone_of(palette)
    preset = catalogue.preset_of(palette)
    tone = {"darker": "dark", "lighter": "light"}.get(changes.tone or "", changes.tone) or here
    wanted = changes.palette
    if wanted == catalogue.BRAND and preset is not None:
        return after, ("The owner's brand colours are only known while the course has its default look: pick a "
                       "palette from the catalogue instead.")
    if isinstance(wanted, OwnPalette):
        after["palette"] = wanted.colours()
    elif wanted and wanted != catalogue.BRAND:
        after["palette"] = catalogue.palette_for(wanted, tone, None)
    elif tone != here:
        # the other tone of the same palette; a custom or brand palette is derived again from its own colours
        after["palette"] = catalogue.palette_for(preset or catalogue.BRAND, tone, palette)
    if changes.font:
        after["font"] = changes.font
    if changes.corner:
        step = _CORNER_STEPS.index(catalogue.corner_name(current["corner"]))
        shift = {"sharper": -1, "rounder": 1}.get(changes.corner)
        name = _CORNER_STEPS[max(0, min(2, step + shift))] if shift else changes.corner
        after["corner"] = catalogue.CORNERS[name]
    if changes.backdrop:
        after["backdrop"] = changes.backdrop
    if changes.layouts:
        after["layouts"].update(changes.layouts.chosen())
    if changes.icons is not None and changes.icons != (current.get("icons") or {}).get("enabled", True):
        after["icons"] = {"enabled": changes.icons}
    if changes.components:
        art = current.get("artDirection")
        if not art:
            # the concept is required wherever an art direction is stored, and CozX does not invent one
            return after, NO_ART_FOR_PARTS
        after["artDirection"] = {**art, "components": {**(art.get("components") or {}), **changes.components.chosen()}}
    return after, None


async def update_course_style(ctx: RunContext[AgentDeps], changes: StyleChanges) -> dict[str, Any] | ToolReturn:
    """Change the look of the course's lessons as the instructor asked, from the catalogue in your instructions: a
    palette (a catalogue id, or colours of your own), darker or lighter, the font, the corners, the backdrop, the layout
    of one kind of scene, the icons on or off for the whole course, or the style of a page part (the frame, code block,
    cards, list markers, heading accent: "a terminal-style code block", "no progress bar"). Use it only when the instructor
    names such a change. When they only ask to change the look or to see other looks, call propose_course_styles
    instead. The instructor sees the look before and after.

    Args:
        changes: Only what the instructor asked for; leave the rest out. `components` goes in a call of its own.
    """
    course_id = course_on_screen(ctx)
    asked = changes.model_dump(exclude_none=True)
    if not asked:
        raise ModelRetry("Give at least one change from the catalogue.")
    if "components" in asked and len(asked) > 1:
        raise ModelRetry("Change the page parts in a call of their own, apart from the colours, font, corners, backdrop, "
                         "layouts and icons: call again with only `components`, then with the rest.")
    if "components" in asked and not changes.components.chosen():
        raise ModelRetry("Name at least one page part and its style in `components`.")
    try:
        current = await _read_style(ctx, course_id)
        if current["source"] == "TEMPLATE":
            return {"changed": False, "note": "This course follows the instructor's PowerPoint template, so its look "
                                              "comes from the template. Offer other looks with propose_course_styles "
                                              "if they want to move away from it."}
        before = current["style"]
        after, impossible = _restyled(before, changes)
        if impossible:
            return {"changed": False, "note": impossible}
        if isinstance(changes.palette, OwnPalette):
            # a palette of the model's own goes through learning's check, which raises any pair hard to read (BR-AIS-20)
            after = _spec_of(await ctx.deps.client.request(LEARNING, "POST", CHECK_PATH, ctx.deps.user.token,
                                                           json={"spec": after})) or after
        if after == before:
            return {"changed": False, "note": "The course already looks like that: say so in one sentence, then offer other looks with propose_course_styles."}
        saved = await ctx.deps.client.request(LEARNING, "PUT", STYLE_PATH.format(course_id), ctx.deps.user.token,
                                              json={"source": "COZX", "spec": after})
    except ToolHttpError as exc:
        return {"changed": False, "note": _refusal(exc)}
    card = {"before": before, "after": _spec_of(saved) or after}
    if changes.components:
        card = {"kind": "components", **card}
    return ToolReturn(return_value="The new look is saved and shown on screen, before and after. Say in one sentence "
                                   "what changed; lessons already exported keep the look they were made with.",
                      metadata={"events": [("style_changed", card)]})


def layout_model(ctx: RunContext[AgentDeps]) -> Model:
    """The layout writer runs on the turn's own model (the user's choice), so its tokens are the turn's."""
    return ctx.model


async def _course_layout_hints(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any] | None:
    """The course's layout set as the scene writer reads it (`layouts.hints_of`); None when there is no set, the course
    follows a template, or learning cannot be read (the job then offers family A's variants, BR-AIS-18)."""
    try:
        current = await _read_style(ctx, course_id)
    except (ToolHttpError, ModelRetry):
        return None
    if current["source"] == "TEMPLATE" or current["style"].get("template"):
        return None
    return hints_of(current["style"].get("layoutSet"))


TEMPLATE_COURSE = ("This course follows the instructor's PowerPoint template, so its layouts come from the template "
                   "and CozX cannot design others for it. Tell the instructor; they can pick another look first with "
                   "propose_course_styles.")


async def _layout_context(ctx: RunContext[AgentDeps]) -> tuple[str, dict[str, Any], str, list[dict[str, Any]]]:
    """The course on screen, its style as learning has it, its topic and the scenes of its drafts: the text a layout
    set is fitted to. Raises ToolHttpError when learning refuses the style."""
    course_id = course_on_screen(ctx)
    current = await _read_style(ctx, course_id)
    topic = ""
    try:
        topic = (await course_for_editor(ctx.deps.client, ctx.deps.user, course_id)).get("title") or ""
    except ProblemDetailException:
        pass
    scenes: list[dict[str, Any]] = []
    scenes_of = getattr(ctx.deps.lesson_drafts, "scenes_of_course", None)
    if scenes_of is not None:
        try:
            scenes = await scenes_of(course_id)
        except ProblemDetailException:
            pass
    return course_id, current, topic, scenes


async def _apply_layout_set(ctx: RunContext[AgentDeps], course_id: str, current: dict[str, Any],
                            layout_set: dict[str, Any]) -> ToolReturn:
    """Save the set in the course's style (learning checks it again and the caller's role), and show before and after
    with undo (BR-AIS-24). Scenes name slots, so no draft is touched (BR-AIS-30)."""
    before = current["style"]
    after = {**before, "layoutSet": layout_set}
    checked = _spec_of(await ctx.deps.client.request(LEARNING, "POST", CHECK_PATH, ctx.deps.user.token,
                                                     json={"spec": after})) or after
    saved = _spec_of(await ctx.deps.client.request(LEARNING, "PUT", STYLE_PATH.format(course_id), ctx.deps.user.token,
                                                   json={"source": "COZX", "spec": checked})) or checked
    events: list[tuple[str, Any]] = [("style_changed", {"kind": "layouts", "before": before, "after": saved})]
    return ToolReturn(return_value="The layouts are saved and shown on screen, before and after; every lesson of the "
                                   "course draws its scenes from them. Say in one or two sentences what the new layouts "
                                   "are like; lessons already exported keep the look they were made with.",
                      metadata={"events": events})


def _failed(problems: list[str], level: Literal["course", "lesson", "page"] = "course") -> dict[str, Any]:
    keeps = {"course": "the course keeps the layouts it has", "lesson": "the lesson keeps the layouts it has",
             "page": "the scene keeps the page it has"}[level]
    return {"changed": False, "note": f"The layouts did not pass the check after two tries, so {keeps}. Tell the "
                                      "instructor what was wrong and offer to try again with a simpler request: "
                                      + "; ".join(problems[:4])}


HEX_COLOUR = re.compile(r"^#[0-9A-Fa-f]{6}$")
NO_ART_YET = ("This course had no art direction yet, so CozX designed one first (the idea, colours, font and motif) and "
              "then the layouts that follow it. ")


async def _brand_colour(ctx: RunContext[AgentDeps]) -> str | None:
    """The brand colour of the caller's brand kit as #RRGGBB, or None (no kit, no colour, or the kit cannot be read)."""
    try:
        kit = await ctx.deps.client.request(LEARNING, "GET", KIT_PATH, ctx.deps.user.token)
    except ToolHttpError:
        return None
    colour = kit.get("brandColor") if isinstance(kit, dict) else None
    return colour if isinstance(colour, str) and HEX_COLOUR.match(colour) else None


def _art_failed(what: str, problems: list[str]) -> dict[str, Any]:
    return {"changed": False, "note": f"{what} did not pass the check after two tries, so nothing was saved and the "
                                      "course keeps its look and layouts. Tell the instructor what was wrong and offer to "
                                      "try again with a simpler request: " + "; ".join(problems[:4])}


COURSES_PATH = "/api/v1/learning/instructor/courses"


async def _other_courses_parts(ctx: RunContext[AgentDeps], course_id: str) -> list[dict[str, Any]]:
    """The backdrop and parts of the caller's most recent other owned courses that have an art direction, for the idea to
    keep apart from (BR-AIS-38). Best effort: anything learning refuses or cannot answer is left out."""
    try:
        body = await ctx.deps.client.request(LEARNING, "GET", COURSES_PATH, ctx.deps.user.token,
                                             params={"page": 1, "size": MAX_OTHER_COURSES + 1, "role": "OWNER"})
    except ToolHttpError:
        return []
    rows = body.get("data") if isinstance(body, dict) else body
    ids = [r["id"] for r in rows or [] if isinstance(r, dict) and r.get("id") and r["id"] != course_id][:MAX_OTHER_COURSES]
    found = []
    for other in ids:
        try:
            style = (await _read_style(ctx, other))["style"]
        except ToolHttpError:
            continue
        art = style.get("artDirection") or {}
        if art.get("components") or art.get("concept"):
            found.append({"background": style.get("backdrop"), **(art.get("components") or {})})
    return found


async def _design_art(ctx: RunContext[AgentDeps], course_id: str, current: dict[str, Any], topic: str,
                      scenes: list[dict[str, Any]], request: str, different: bool) -> dict[str, Any] | ToolReturn:
    """The course's art direction, its motif and a layout set that follows them, applied as one new style version
    (UC-AIS-10, BR-AIS-33..35). Raises ToolHttpError when learning refuses."""
    before, model = current["style"], layout_model(ctx)
    old = (before.get("artDirection") or {}).get("concept")
    checked: dict[str, Any] = {}

    async def verify(draft: ArtDirectionDraft) -> list[str]:
        spec = {**before, "palette": draft.colours(), "font": draft.font, "backdrop": draft.backdrop,
                "artDirection": draft.stored()}
        try:
            body = await ctx.deps.client.request(LEARNING, "POST", CHECK_PATH, ctx.deps.user.token, json={"spec": spec})
        except ToolHttpError as exc:
            if exc.status in (400, 422):
                return [exc.detail]
            raise
        checked["spec"] = _spec_of(body) or spec
        return []

    art = await design_art_direction(topic, request, before, scenes, model, ctx.usage, brand=await _brand_colour(ctx),
                                     avoid_concept=old if different else None, verify=verify, seed=course_id,
                                     used=await _other_courses_parts(ctx, course_id))
    if art.draft is None:
        return _art_failed("The art direction", art.problems)
    motif, _ = await draw_motif(art.draft.concept, art.draft.motifIdea, model, ctx.usage)
    direction = art.draft.stored(motif)
    styled = {**checked["spec"], "backdrop": art.draft.backdrop, "artDirection": direction}
    designed = await design_set(request, topic, styled, scenes, model, ctx.usage, art_direction=direction)
    if designed.layout_set is None:
        return _art_failed("The layouts", designed.problems)
    after = {**styled, "layoutSet": designed.layout_set}
    final = _spec_of(await ctx.deps.client.request(LEARNING, "POST", CHECK_PATH, ctx.deps.user.token,
                                                   json={"spec": after})) or after
    saved = _spec_of(await ctx.deps.client.request(LEARNING, "PUT", STYLE_PATH.format(course_id), ctx.deps.user.token,
                                                   json={"source": "COZX", "spec": final})) or final
    card = {"kind": "artDirection", "concept": direction["concept"], "before": before, "after": saved}
    return ToolReturn(
        return_value="The art direction and the layouts that follow it are saved and shown on screen, before and after. "
                     f"Say in two sentences what the idea is ({direction['concept']}) and how the pages show it"
                     + ("" if motif else "; the motif could not be drawn, so the pages use glyphs and patterns only, "
                                         "and say so")
                     + ". The instructor can undo it from the card or ask for another idea; then call "
                       "design_course_art with different true. Lessons already exported keep the look they were made with.",
        metadata={"events": [("style_changed", card)]})


async def design_course_art(ctx: RunContext[AgentDeps], request: str = "", different: bool = False) -> dict[str, Any] | ToolReturn:
    """Give the course an art direction and layouts that follow it: one idea (a picture from the course's own world),
    how type and colour are used, a drawn motif, a palette and a font to match, then a layout set that shows the idea on
    every page. It is checked and applied at once as one change, and the instructor sees before and after and can undo it
    or ask for another idea. Use it when the instructor asks for a new look with an idea behind it, a different feel, or
    "another idea" (then different is true). The course owner's brand colour is kept.

    Args:
        request: What the instructor wants in their words (for example "like a spreadsheet"); empty asks for an idea
            that suits the course.
        different: True when the instructor does not like the current idea and wants another one.
    """
    try:
        course_id, current, topic, scenes = await _layout_context(ctx)
        if current["source"] == "TEMPLATE" or current["style"].get("template"):
            return {"changed": False, "note": TEMPLATE_COURSE}
        return await _design_art(ctx, course_id, current, topic, scenes, request, different)
    except ToolHttpError as exc:
        return {"changed": False, "note": _refusal(exc)}


async def design_course_layouts(ctx: RunContext[AgentDeps], request: str) -> dict[str, Any] | ToolReturn:
    """Design a new set of page layouts for the course's lessons: two or three variants for each kind of scene,
    fitted to the course's own text and colours and to its art direction. Use it only when the instructor asks for new
    layouts. A course with no art direction yet gets one first (see design_course_art). The set is checked and applied at
    once, and the instructor sees before and after and can undo it.

    Args:
        request: What the instructor wants in their words (for example "airy, with big cards"); an empty request asks
            for a fresh set that suits the course.
    """
    try:
        course_id, current, topic, scenes = await _layout_context(ctx)
        if current["source"] == "TEMPLATE" or current["style"].get("template"):
            return {"changed": False, "note": TEMPLATE_COURSE}
        if not current["style"].get("artDirection"):
            done = await _design_art(ctx, course_id, current, topic, scenes, request, False)
            if isinstance(done, ToolReturn):
                return ToolReturn(return_value=NO_ART_YET + str(done.return_value), metadata=done.metadata)
            return {**done, "note": NO_ART_YET + done["note"]}
        designed = await design_set(request, topic, current["style"], scenes, layout_model(ctx), ctx.usage,
                                    art_direction=current["style"]["artDirection"])
        if designed.layout_set is None:
            return _failed(designed.problems)
        return await _apply_layout_set(ctx, course_id, current, designed.layout_set)
    except ToolHttpError as exc:
        return {"changed": False, "note": _refusal(exc)}


async def revise_course_layout(ctx: RunContext[AgentDeps], kind: Literal["title", "bullets", "code", "compare", "takeaway"],
                               variant_id: str, request: str) -> dict[str, Any] | ToolReturn:
    """Redo one variant of the course's own layout set, as the instructor asked, and keep the rest. Use it only when
    the instructor asks to change a layout of the set. The set is checked and applied at once, with before and after.

    Args:
        kind: The kind of scene the variant is for.
        variant_id: The id of the variant, from the course's layout set.
        request: What the instructor wants changed, in their words.
    """
    if not (request or "").strip():
        raise ModelRetry("Say what to change in the layout.")
    try:
        course_id, current, topic, scenes = await _layout_context(ctx)
        if current["source"] == "TEMPLATE" or current["style"].get("template"):
            return {"changed": False, "note": TEMPLATE_COURSE}
        layout_set = current["style"].get("layoutSet")
        if not layout_set:
            return {"changed": False, "note": "The course uses Cinx's default layouts, which cannot be edited one by "
                                              "one. Offer design_course_layouts to make a set of its own."}
        ids = [v["id"] for v in layout_set["variants"].get(kind, [])]
        if variant_id not in ids:
            return {"changed": False, "note": f"The {kind} layouts of this course are {', '.join(ids)}: use one of them."}
        designed = await revise_variant(kind, variant_id, request, layout_set, topic, current["style"], scenes,
                                        layout_model(ctx), ctx.usage)
        if designed.layout_set is None:
            return _failed(designed.problems)
        return await _apply_layout_set(ctx, course_id, current, designed.layout_set)
    except ToolHttpError as exc:
        return {"changed": False, "note": _refusal(exc)}


async def _lesson_layer(ctx: RunContext[AgentDeps]) -> tuple[dict[str, Any], dict[str, Any], str] | dict[str, Any]:
    """What the lesson-level tools start from: (the course's style as learning has it, the open draft's view, the course's
    topic), or the `{"changed": False, "note"}` answer when there is nothing to work on: no access to drafts, a course on
    its PowerPoint template (BR-AIS-25), no draft, or a draft still being written."""
    course_id, lesson_id = course_on_screen(ctx), _lesson_on_screen(ctx)
    if ctx.deps.lesson_drafts is None:
        return {"available": False}
    try:
        current = await _read_style(ctx, course_id)
    except ToolHttpError as exc:
        return {"changed": False, "note": _refusal(exc)}
    if current["source"] == "TEMPLATE" or current["style"].get("template"):
        return {"changed": False, "note": TEMPLATE_COURSE}
    draft = await ctx.deps.lesson_drafts.read(course_id, lesson_id)
    if draft is None or draft["status"] != "OPEN":
        return {"changed": False, "note": "This lesson has no finished AI draft yet: its layouts can be designed once the "
                                          "first draft is written."}
    topic = ""
    try:
        topic = (await course_for_editor(ctx.deps.client, ctx.deps.user, course_id)).get("title") or ""
    except ProblemDetailException:
        pass
    return current, draft, topic


def _stale() -> dict[str, Any]:
    return {"changed": False, "error": "CONFLICT: the draft changed. Call lesson_draft_read and apply the request again."}


def _scene_of(draft: dict[str, Any], scene_id: str) -> dict[str, Any]:
    scene = next((s for s in draft["scenes"] if s["id"] == scene_id), None)
    if scene is None or scene.get("pending"):
        raise ModelRetry(f"No written scene {scene_id} in this draft: use an id from lesson_draft_read.")
    return scene


async def design_lesson_layouts(ctx: RunContext[AgentDeps], request: str) -> dict[str, Any] | ToolReturn:
    """Design the layouts of this lesson alone: two to four variants for each kind of scene, fitted to this lesson's own
    text and the course's colours, used instead of the course's layouts for this lesson. Use it only when the instructor
    asks for the lesson to look different from the rest of the course. Anyone who can edit the lesson may ask. The set is
    checked and applied at once, and the instructor sees before and after and can undo it.

    Args:
        request: What the instructor wants in their words; an empty request asks for a set that suits this lesson.
    """
    found = await _lesson_layer(ctx)
    if isinstance(found, dict):
        return found
    current, draft, topic = found
    try:
        designed = await design_set(request, topic, current["style"], draft["scenes"], layout_model(ctx), ctx.usage,
                                    art_direction=current["style"].get("artDirection"))
        if designed.layout_set is None:
            return _failed(designed.problems, "lesson")
        saved = await ctx.deps.lesson_drafts.set_layout_set(draft["id"], draft["version"], designed.layout_set)
    except ProblemDetailException as exc:
        if exc.status == 409:
            return _stale()
        if exc.status in (400, 404):
            return {"changed": False, "note": exc.detail}
        raise
    card = {"kind": "lessonLayouts", "draftId": saved["id"], "version": saved["version"],
            "before": draft.get("layoutSet"), "after": saved["layoutSet"]}
    return ToolReturn(return_value="The lesson's own layouts are saved and shown on screen, before and after. Say in one or "
                                   "two sentences what they are like; scenes already written pick pages from them by "
                                   "slot, and the instructor can undo the change from the card.",
                      metadata={"events": [("style_changed", card), ("artifact", artifact_event(saved))]})


async def design_scene_page(ctx: RunContext[AgentDeps], scene_id: str, request: str) -> dict[str, Any] | ToolReturn:
    """Design a page for one scene alone, for content that needs more than the layout set offers (a big diagram, an
    unusual table): one variant fitted to that scene's text, used for that scene only. Use it only when the instructor asks
    for it. Anyone who can edit the lesson may ask. It is checked and applied at once, with before and after and undo.

    Args:
        scene_id: The id of the scene, from lesson_draft_read.
        request: What the instructor wants the page to be like, in their words.
    """
    found = await _lesson_layer(ctx)
    if isinstance(found, dict):
        return found
    current, draft, topic = found
    scene = _scene_of(draft, scene_id)
    try:
        designed = await design_page(scene["kind"], request, scene, topic, current["style"], layout_model(ctx), ctx.usage)
        if designed.layout_set is None:
            return _failed(designed.problems, "page")
        saved, _ = await ctx.deps.lesson_drafts.edit(
            draft["id"], draft["version"], [UpdateScene(op="update", sceneId=scene_id, page=designed.layout_set)])
    except ProblemDetailException as exc:
        if exc.status == 409:
            return _stale()
        if exc.status in (400, 404):
            return {"changed": False, "note": exc.detail}
        raise
    saved.pop("sceneChanges", None)
    after = next(s for s in saved["scenes"] if s["id"] == scene_id).get("page")
    card = {"kind": "scenePage", "draftId": saved["id"], "version": saved["version"], "sceneId": scene_id,
            "before": scene.get("page"), "after": after}
    return ToolReturn(return_value="The scene's own page is saved and shown on screen, before and after. Say in one "
                                   "sentence what it is like; the instructor can undo it from the card.",
                      metadata={"events": [("style_changed", card), ("artifact", artifact_event(saved))]})


async def draw_scene_illustration(ctx: RunContext[AgentDeps], scene_id: str, request: str) -> dict[str, Any] | ToolReturn:
    """Draw an illustration for one scene: a small diagram of steps, a flow or two sides, in the course's colours, shown
    where the scene's page has an illustration region. Use it only when the instructor asks for a drawing (CozX adds
    them itself while writing a first draft). To remove one, lesson_draft_edit with "illustration": null.

    Args:
        scene_id: The id of the scene, from lesson_draft_read.
        request: What the drawing should show, in the instructor's words.
    """
    if not (request or "").strip():
        raise ModelRetry("Say what the illustration should show.")
    found = await _lesson_layer(ctx)
    if isinstance(found, dict):
        return found
    current, draft, _ = found
    scene = _scene_of(draft, scene_id)
    drawing, problems = await draw(request, scene, layout_model(ctx), ctx.usage)
    if drawing is None:
        return {"changed": False, "note": "The drawing did not pass the check after two tries, so the scene keeps what it "
                                          "has. Tell the instructor and offer to try again with a simpler idea: "
                                          + "; ".join(problems[:3])}
    op = {"op": "update", "sceneId": scene_id, "illustration": drawing}
    note = "Say in one sentence what the drawing shows; remove it with lesson_draft_edit if the instructor does not like it."
    if not scene.get("page"):
        options = applicable(draft.get("layoutSet"), hints_of(current["style"].get("layoutSet")))[scene["kind"]]
        layout = settle_slot(scene.get("layout"), options, True)
        if layout != scene.get("layout"):
            op["layout"] = layout
        elif slot_of(layout) is not None and not any(o.get("illustration") for o in options):
            note = ("The drawing is saved, but no page variant of this kind has an illustration region, so it will not "
                    "show. Tell the instructor and offer design_scene_page to draw a page for this scene.")
    try:
        saved, _ = await ctx.deps.lesson_drafts.edit(draft["id"], draft["version"], [UpdateScene.model_validate(op)])
    except ProblemDetailException as exc:
        if exc.status == 409:
            return _stale()
        if exc.status in (400, 404):
            return {"changed": False, "note": exc.detail}
        raise
    saved.pop("sceneChanges", None)
    return ToolReturn(return_value={"changed": True, "version": saved["version"], "note": note},
                      metadata={"events": [("artifact", artifact_event(saved))]})


def _counted(scenes: list[dict[str, Any]]) -> str:
    """The card's summary when the model gave none: how many scenes were changed, added and removed."""
    updated = sum(1 for s in scenes if "before" in s and "after" in s)
    added = sum(1 for s in scenes if "before" not in s)
    removed = sum(1 for s in scenes if "after" not in s)
    return ", ".join(f"{n} {word}" for n, word in ((updated, "updated"), (added, "added"), (removed, "removed")) if n) \
        or "Scenes reordered"


CONTENT_INSTRUCTIONS = (
    "You work on the script of one lesson: scenes of what the screen shows and what the narrator says. Always "
    "read the draft with lesson_draft_read first. With no lesson on screen, find the one the instructor means with "
    "learning_get_draft_curriculum and pass its id to propose_scene_outline instead. When the lesson has no draft yet: ask what is open (at most "
    "three questions), show the scenes with propose_scene_outline, wait for the instructor to approve, then "
    "call lesson_draft_start with that outline's id; you do not write the scenes yourself. When it has one, "
    "edit with lesson_draft_edit using the version you just read. 'Scene n' means the n-th scene in that list. Change only what the instructor asked; keep their "
    "wording elsewhere. Only claim a new edit after the relevant draft, illustration or style tool confirms a save "
    "this turn. A changed=false result means nothing was saved. Distinguish past revisions from new changes. "
    "Reading a draft, proposing an outline or seeing a past edit does not confirm a new change. "
    "On-screen text stays short, narration is spoken sentences without Markdown. "
    "Read named lessons with learning_read_lesson. Prefer the brief, existing draft and relevant materials_search "
    "passages. Before writing a scene or a fact the draft does not hold, call materials_search, even when the draft's "
    "sources look unrelated. If missing or insufficient, use general teaching knowledge without requiring uploads. Tell the instructor "
    "before the outline or edit which ideas come from AI knowledge and need review, including mixed-source work. "
    "If explicitly restricted to documents, search first, set materials_only=true on propose_scene_outline, and "
    "ask for missing evidence instead of adding unsupported content. Never invent citations or contradict supplied facts. "
    "A small, specific edit, such as adding one scene on a named topic, needs no question (pick the scene kind yourself) and no "
    "outline: make it. For a larger rewrite or a new structure, show the scenes with propose_scene_outline "
    "first and edit once the instructor approves.\n\n"
)

LOOK_INSTRUCTIONS = (
    "The course also has a look (colours, font, corners, backdrop, scene layouts). You change it only on two "
    "occasions: when a tool result tells you the course has no look yet, call propose_course_styles once; and "
    "when the instructor asks to change or see other looks, call update_course_style for a specific change "
    "(darker, lighter, a palette, the font, the corners, the backdrop, a scene kind's layout, a page part's style) or "
    "propose_course_styles for 'show me other looks'. Never change the look on your own. Pick only from this "
    "catalogue; a font, layout or effect outside it is something you cannot do yet, so say so and offer the "
    "nearest one (a palette of your own colours is allowed):\n" + catalogue.catalogue_text() + "\n"
    + catalogue.own_palette_text() + "\n\n"
    "The art direction also styles each page part for the whole course, from this library (one id per part; the "
    "backdrop above is the background). When the instructor asks for another style of one part (a terminal code "
    "block, no progress bar, numbered lists), call update_course_style with only `components` (the parts to "
    "change); for 'no progress bar' pick a frame whose progress is none. A course with no art direction cannot "
    "change a part: the tool says so, and you offer design_course_art. Never change a part on your own:\n"
    + components_text(with_background=False) + "\n\n"
    "Layouts come in three levels: the course's set, the lesson's own set, and a page for one scene. Only when the "
    "instructor asks for new layouts: design_course_layouts for the whole course (the owner or a manager; to "
    "change one layout of it, revise_course_layout; a course with no art direction yet gets one first), "
    "design_course_art when the instructor wants a new look with an idea behind it or asks for another idea "
    "(different true): it writes the course's art direction (an idea, a motif, colours, font) and the layouts "
    "that follow it as one change the instructor can undo, and keeps the owner's brand colour; "
    "design_lesson_layouts for this lesson alone, "
    "design_scene_page for one scene, and draw_scene_illustration for a drawing in one scene (to remove a "
    "drawing or a page, lesson_draft_edit with null). Anyone who can edit the lesson may ask for the last "
    "three. Never design or change layouts, pages or drawings on your own: CozX already picks a page slot per "
    "scene and adds a few illustrations while writing a first draft. A course that follows the instructor's "
    "PowerPoint template cannot have any of them, and only the course owner or a manager can change the "
    "course's look: say so plainly when a tool tells you. Icons: you pick them when the instructor asks for "
    "them (an icon per line goes in lesson_draft_edit), and turn them off or on for the whole course with "
    "update_course_style (icons)."
)

# stands in for LOOK_INSTRUCTIONS while the look tools are still closed
CLOSED_LOOK = (
    "The course also has a look (colours, font, corners, backdrop, scene layouts, page parts, icons on or off), and "
    "the lesson has layouts, scene pages and drawings. To change or propose any of these, call open_look_tools first: "
    "it gives you those tools and what they accept. Call it too when a tool result tells you the course has no look "
    "yet. Never change the look on your own. Icons the instructor asks for go per line in lesson_draft_edit."
)


def open_look_tools(ctx: RunContext[AgentDeps]) -> str:
    """Show the tools and the catalogue for the course's look, layouts, scene pages and drawings. Call it before any
    change to how the lesson or course looks."""
    return LOOK_INSTRUCTIONS


async def _look_opened(ctx: RunContext[AgentDeps], definition: ToolDefinition) -> ToolDefinition | None:
    # a started draft may be told to propose looks, so it opens them too
    return definition if called(ctx.messages, {"open_look_tools", "lesson_draft_start"}) else None


def build_toolset() -> FunctionToolset:
    """Every tool of the capability; the look tools stay hidden until the conversation opened them."""
    look = [(propose_course_styles, 4), (update_course_style, 4), (design_course_layouts, 2), (design_course_art, 2),
            (revise_course_layout, 2), (design_lesson_layouts, 2), (design_scene_page, 2), (draw_scene_illustration, 2)]
    # what rewrites a draft or the course's look runs one at a time, so calls of one reply never save over each other
    return FunctionToolset([lesson_draft_read, lesson_draft_start, Tool(lesson_draft_edit, sequential=True),
                            learning_read_lesson, materials_search,
                            learning_get_draft_curriculum, open_look_tools,
                            *(Tool(tool, max_retries=retries, prepare=_look_opened, sequential=True) for tool, retries in look)],
                           id=LESSON_AUTHOR_CAPABILITY)


toolset = build_toolset()

lesson_author = registry.register(
    Capability(
        id=LESSON_AUTHOR_CAPABILITY,
        persona=Persona.INSTRUCTOR,
        title="Write and edit the AI lesson draft",
        description="Write the first draft of the lesson on screen (video script or reading; a reading exports to a PDF file) from an approved scene "
                    "outline, then rewrite, shorten, add, remove or reorder its scenes, using the brief, available "
                    "materials and general knowledge. Propose and change the course's look, and design layouts and illustrations at the "
                    "course, lesson and scene level.",
        instructions=CONTENT_INSTRUCTIONS + CLOSED_LOOK,
        toolset=toolset,
        # the course editor's CozX column (instructor_course) reads and edits drafts too
        placements=frozenset({Placement.INSTRUCTOR_LESSON_DRAFT.value, Placement.INSTRUCTOR_COURSE.value}),
        risk=RiskTier.LOW,
        eval_suite="evals/lesson_author.py",
    )
)
