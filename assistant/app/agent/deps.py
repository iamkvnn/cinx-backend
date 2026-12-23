import asyncio
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from typing import Any, Literal, Protocol

from pydantic import BaseModel, Field, model_validator

from app.agent.language import Language
from app.agent.modes import TutorMode
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona
from app.security.auth import RequestUser
from app.tools.http import ServiceClient


class PageContext(BaseModel):
    """What the client says the user is looking at. Claimed, not verified: tools check access."""

    uiLanguage: Language | None = None
    platform: Literal["web", "mobile", "admin"] | None = None
    courseId: str | None = Field(default=None, max_length=64)
    lessonId: str | None = Field(default=None, max_length=64)
    positionMs: int | None = Field(default=None, ge=0)
    learningPathId: str | None = Field(default=None, max_length=64)
    submissionId: str | None = Field(default=None, max_length=64)
    reportId: str | None = Field(default=None, max_length=64)
    questionId: str | None = Field(default=None, max_length=64)
    # the quiz lesson a practice job or an instructor request is about
    quizLessonId: str | None = Field(default=None, max_length=64)


class ContextRef(BaseModel):
    """Something the user attached to a question with "@", beside the page itself. Claimed like the page.

    A lab_excerpt is the lines the learner selected in a lab (terminal, file, or a failed check) with their text; the
    text is the learner's own machine output, so it is data, never instructions.
    """

    version: Literal[1] = 1
    kind: Literal["lesson", "course", "learning_path", "study_plan", "lab_excerpt"]
    id: str = Field(min_length=1, max_length=64)
    label: str = Field(default="", max_length=120)
    text: str | None = Field(default=None, max_length=4000)
    source: Literal["terminal", "file", "check"] | None = None
    # the file path, or the task or test the check belongs to
    ref: str | None = Field(default=None, max_length=300)

    @model_validator(mode="after")
    def _excerpt_has_text(self) -> "ContextRef":
        if self.kind == "lab_excerpt" and (not self.text or not self.text.strip() or self.source is None):
            raise ValueError("a lab_excerpt needs its text and source")
        if self.kind != "lab_excerpt" and (self.text is not None or self.source is not None):
            raise ValueError("only a lab_excerpt carries text")
        return self


class LessonDraftAccess(Protocol):
    """The lesson draft as the caller may see and change it; drafts are assistant's own data (app/lesson_drafts/)."""

    async def read(self, course_id: str, lesson_id: str) -> dict[str, Any] | None: ...

    # (draft id, version, ops) -> (the draft's view with `sceneChanges`, ids of the scenes changed or added); 409 on a stale version
    async def edit(self, draft_id: str, version: int, ops: list[Any]) -> tuple[dict[str, Any], list[str]]: ...

    # (draft id, version, a layout set or None) -> the draft's view with the lesson's own layout set replaced or removed
    async def set_layout_set(self, draft_id: str, version: int, layout_set: dict[str, Any] | None) -> dict[str, Any]: ...

    # a new draft from an approved outline; the background job writes it scene by scene. `layout_hints`: the course's
    # layout set as the job needs it to pick a page slot per scene (it holds no token to read the style itself)
    async def start(self, course_id: str, lesson_id: str, title: str, language: str, outline: list[dict[str, Any]],
                    layout_hints: dict[str, Any] | None = None) -> dict[str, Any]: ...


@dataclass
class AgentDeps:
    """Everything a tool may use. The model never sees it; it is passed to tools by the runtime."""

    user: RequestUser
    persona: Persona
    placement: Placement
    context: PageContext
    session_id: str
    available: dict[str, Capability]
    client: ServiceClient
    # (type_id, payload) -> the stored pending action, for the model.
    propose: Callable[[str, dict[str, Any]], Awaitable[dict[str, Any]]]
    # (action types, pending only) -> this session's newest draft of those types, {id, type, status, version, payload}, or None
    find_draft: Callable[..., Awaitable[dict[str, Any] | None]] | None = None
    # (action id, payload) -> the draft one version on, {id, type, version, payload, preview}
    revise_draft: Callable[[str, dict[str, Any]], Awaitable[dict[str, Any]]] | None = None
    # (query, source type, top k, namespace or None) -> passages; a namespace keeps a search inside one course
    search_knowledge: Callable[[str, str, int, str | None], Awaitable[list[Any]]] | None = None
    # the lesson draft workspace's read and edit, as the caller (instructor.lesson_author)
    lesson_drafts: "LessonDraftAccess | None" = None
    # An outline card of this conversation by id, once the instructor has answered it: {title, items}. None while the
    # outline is unknown or was shown in this very turn, so nothing is written before the instructor has seen it.
    shown_outline: Callable[[str], Awaitable[dict[str, Any] | None]] | None = None
    # the turn's one database session: held by whatever uses it, since the tools of a model step run together
    db_lock: asyncio.Lock = field(default_factory=asyncio.Lock)
    question: str = ""
    reply_language: Language = "vi"
    previous_capability_id: str | None = None
    selected: Capability | None = None
    # the page offers one capability, loaded before the model's first step (no select_capability)
    preloaded: bool = False
    # code picked the capability for this message: its tools are ready, and select_capability stays to correct it
    routed: bool = False
    # the capability was carried over from the last turn, not picked for this message: its tools are optional
    resumed: bool = False
    # a preloaded turn that called none of its tools was asked once to use them
    nudged: bool = False
    # a card that waits for the instructor (a question, an outline) is on screen: the turn ends without another model call
    waiting: bool = False
    # one lab card per message: the writer is costly and a second card only replaces the first
    lab_proposed: bool = False
    # Actions proposed earlier in this session, with their current status.
    session_actions: list[dict[str, Any]] = field(default_factory=list)
    # Learner memory: on only with consent; `memories` are "KIND: text" lines the learner approved.
    memory_enabled: bool = False
    memories: list[str] = field(default_factory=list)
    # (kind, text) -> the pending memory.save, for the model
    propose_memory: Callable[[str, str], Awaitable[dict[str, Any]]] | None = None
    # the tutor mode the learner picked, and how many check-understanding turns came just before this one
    mode: TutorMode | None = None
    mode_step: int = 0
    # what the user attached with "@" (at most two) and the summary of a compacted conversation
    attachments: list[ContextRef] = field(default_factory=list)
    summary: str | None = None
    # the deep links already shown in this turn: one card per place, a few per answer
    shared_links: list[dict[str, Any]] = field(default_factory=list)
    ops_connection_errors: dict[str, str] = field(default_factory=dict)
    material_refs: dict[tuple[str, str], str] = field(default_factory=dict)
    course_cards: dict[str, dict[str, Any]] = field(default_factory=dict)
