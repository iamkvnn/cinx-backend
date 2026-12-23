"""The lesson draft's scenes and the operations that edit them; the web's `lesson-ai` types mirror these."""

import re
from typing import Annotated, Any, Literal

from pydantic import BaseModel, Field, model_serializer, model_validator

from app.lesson_drafts.sentences import split_sentences


SceneKind = Literal["title", "bullets", "code", "compare", "takeaway"]
MAX_SCENES = 40
MAX_NARRATION = 1500
# spoken Vietnamese at a teaching pace, about 150 words a minute
WORDS_PER_SECOND = 2.5
MIN_SCENE_SECONDS = 4

Short = Annotated[str, Field(max_length=200)]

FAMILY_A = frozenset({"split", "centred", "list", "spotlight", "wide", "beside", "columns", "table", "card", "tiles"})
# `slot-N` (the N-th variant of its kind in the set that applies), a family-A name (read as slot 1 or 2), or the id of a
# variant an author picked; the renderer resolves it (BR-AIS-30)
Layout = Annotated[str, Field(pattern=r"^[a-z][a-z0-9-]{1,30}$")]
SLOT_PATTERN = re.compile(r"^slot-(\d+)$")
MAX_SLOT = 6
MAX_SCENE_LABEL = 24
ICON_MAX = 80
# the variants of the style's family A, per kind; slot-1 and slot-2 are these in order
LAYOUTS_OF_KIND: dict[str, tuple[str, ...]] = {
    "title": ("split", "centred"), "bullets": ("list", "spotlight"), "code": ("wide", "beside"),
    "compare": ("columns", "table"), "takeaway": ("card", "tiles")}
MAX_STEPS = 24
MAX_LABEL = 40


def code_lines(code: str | None) -> list[str]:
    """The lines a code scene's steps point at (zero-based); trailing blank lines are not lines."""
    return (code or "").rstrip().split("\n") if (code or "").strip() else []


class CodeStep(BaseModel):
    """One beat of a code scene: a line typed in, or a part of a line highlighted with a short note (BR-AIS-16)."""

    action: Literal["type", "focus"]
    line: int = Field(ge=0)
    # focus: the part of the line to highlight, and the note shown beside it
    text: str | None = Field(default=None, max_length=120)
    label: str | None = Field(default=None, max_length=MAX_LABEL)
    # the index of the narration sentence being spoken (BR-AIS-15)
    cue: int = Field(ge=0)

    @model_serializer(mode="wrap")
    def _without_nulls(self, handler):
        # the event contract has no null for text and label
        return {key: value for key, value in handler(self).items() if value is not None}


class SceneSource(BaseModel):
    """Where a scene comes from: a course material and its page or slide, with the passage it follows."""

    materialId: str = Field(min_length=1, max_length=36)
    file: str = Field(max_length=200)
    locator: str = Field(max_length=40)
    quote: str = Field(default="", max_length=300)


class Column(BaseModel):
    title: Short
    items: list[Short] = Field(max_length=6)
    # an icon id `pack:name` of the library (BR-AIS-26); None draws none
    icon: str | None = Field(default=None, max_length=ICON_MAX)

    @model_serializer(mode="wrap")
    def _without_null_icon(self, handler):
        return {key: value for key, value in handler(self).items() if key != "icon" or value is not None}


class SceneContent(BaseModel):
    """What a scene shows and says; the part an author or the model writes."""

    kind: SceneKind
    heading: str = Field(min_length=1, max_length=160)
    lines: list[Short] = Field(default_factory=list, max_length=6)
    code: str | None = Field(default=None, max_length=1200)
    columns: list[Column] | None = Field(default=None, max_length=2)
    narration: str = Field(default="", max_length=MAX_NARRATION)
    # `slot-N`, a family-A name or an author's variant id; None uses the style's first variant for the kind (BR-AIS-18, 30)
    layout: Layout | None = None
    # a page drawn for this scene alone, one layoutVariant of the style spec (BR-AIS-29); wins over every layout set
    page: dict[str, Any] | None = None
    # SVG node data in a 0-100 box (illustration.schema.json), drawn where the layout has an illustration region (BR-AIS-31)
    illustration: dict[str, Any] | None = None
    # a short tag shown where the layout has a label region
    label: str | None = Field(default=None, max_length=MAX_SCENE_LABEL)
    # per line: the index of the narration sentence that speaks it, None to show it at the scene's start (BR-AIS-15)
    cues: list[int | None] | None = Field(default=None, max_length=6)
    # per line: an icon id `pack:name` of the library or None (BR-AIS-26, 28)
    icons: list[Annotated[str, Field(max_length=ICON_MAX)] | None] | None = Field(default=None, max_length=6)
    # a code scene's beats, in order
    steps: list[CodeStep] | None = Field(default=None, max_length=MAX_STEPS)

    @model_validator(mode="after")
    def _shape(self):
        if self.kind == "code" and not (self.code or "").strip():
            raise ValueError("a code scene needs code")
        if self.kind == "compare" and len(self.columns or []) != 2:
            raise ValueError("a compare scene needs two columns")
        slot = SLOT_PATTERN.match(self.layout or "")
        if slot and not 1 <= int(slot.group(1)) <= MAX_SLOT:
            raise ValueError(f"slot-{slot.group(1)} is not a slot: use slot-1 to slot-{MAX_SLOT}")
        if self.layout in FAMILY_A and self.layout not in LAYOUTS_OF_KIND[self.kind]:
            raise ValueError(f"layout {self.layout} is not a {self.kind} layout: use "
                             f"{' or '.join(LAYOUTS_OF_KIND[self.kind])}")
        if self.icons is not None and len(self.icons) != len(self.lines):
            raise ValueError("icons need one entry per line")
        if self.cues is not None or self.steps is not None:
            sentences = len(split_sentences(self.narration))
            if self.cues is not None:
                if len(self.cues) != len(self.lines):
                    raise ValueError("cues need one entry per line")
                if any(cue is not None and not 0 <= cue < sentences for cue in self.cues):
                    raise ValueError("a cue points past the last sentence of the narration")
            if self.steps is not None:
                self._check_steps(sentences)
        return self

    def _check_steps(self, sentences: int) -> None:
        if self.kind != "code":
            raise ValueError("only a code scene has steps")
        lines = code_lines(self.code)
        for step in self.steps or []:
            if step.line >= len(lines):
                raise ValueError("a step points past the last line of the code")
            if step.cue >= sentences:
                raise ValueError("a step points past the last sentence of the narration")
            if step.action == "focus" and (not step.text or step.text not in lines[step.line]):
                raise ValueError("a focus step needs text that occurs in its line")


class Scene(SceneContent):
    id: str = Field(min_length=1, max_length=36)
    seconds: int = 0
    aiContribution: str = Field(default="", max_length=200)
    sources: list[SceneSource] = Field(default_factory=list, max_length=4)
    # "ai" until an author edits what it shows or says; an author's scene needs no source (UC-AIC-02 1a)
    origin: Literal["ai", "instructor"] = "ai"
    # who picked `layout`: the layout pass may redo "ai" picks, never an author's (an unmarked layout is the author's)
    layoutBy: Literal["ai", "author"] | None = None


def estimate_seconds(narration: str) -> int:
    """The preview length of a scene, from its narration; the render measures the real one from the audio."""
    words = len(re.findall(r"\S+", narration))
    return max(MIN_SCENE_SECONDS, round(words / WORDS_PER_SECOND))


class UpdateScene(BaseModel):
    op: Literal["update"]
    sceneId: str = Field(max_length=36)
    kind: SceneKind | None = None
    heading: str | None = Field(default=None, min_length=1, max_length=160)
    lines: list[Short] | None = Field(default=None, max_length=6)
    code: str | None = Field(default=None, max_length=1200)
    columns: list[Column] | None = Field(default=None, max_length=2)
    narration: str | None = Field(default=None, max_length=MAX_NARRATION)
    layout: Layout | None = None
    # null clears it; absent leaves it
    page: dict[str, Any] | None = None
    illustration: dict[str, Any] | None = None
    label: str | None = Field(default=None, max_length=MAX_SCENE_LABEL)
    cues: list[int | None] | None = Field(default=None, max_length=6)
    icons: list[Annotated[str, Field(max_length=ICON_MAX)] | None] | None = Field(default=None, max_length=6)
    steps: list[CodeStep] | None = Field(default=None, max_length=MAX_STEPS)


class InsertScene(BaseModel):
    op: Literal["insert"]
    index: int = Field(ge=0, le=MAX_SCENES)
    scene: SceneContent
    # the web picks the id, so its optimistic row and the stored one match
    sceneId: str | None = Field(default=None, min_length=1, max_length=36)


class DeleteScene(BaseModel):
    op: Literal["delete"]
    sceneId: str = Field(max_length=36)


class MoveScene(BaseModel):
    op: Literal["move"]
    sceneId: str = Field(max_length=36)
    index: int = Field(ge=0, le=MAX_SCENES)


SceneOp = Annotated[UpdateScene | InsertScene | DeleteScene | MoveScene, Field(discriminator="op")]


class DraftPatch(BaseModel):
    version: int = Field(ge=1)
    ops: list[SceneOp] = Field(default_factory=list, max_length=50)
    voice: str | None = Field(default=None, max_length=40)
    # the lesson's own layout set (BR-AIS-29): an object replaces it, null removes it, absent leaves it
    layoutSet: dict[str, Any] | None = None
