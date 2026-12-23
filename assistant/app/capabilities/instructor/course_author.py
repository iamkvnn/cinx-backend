"""Draft the course summary and outline for the instructor; every change waits for approval."""

from decimal import Decimal
from typing import Any, Literal

from pydantic import AliasChoices, BaseModel, Field
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.instructor.common import (
    call_learning,
    editor_course,
    course_on_screen,
    learning_get_course_draft,
    learning_get_draft_curriculum,
    materials_search,
)
from app.capabilities.instructor.lesson_content import learning_read_lesson
from app.tools.course import editable_or_published
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


class Source(BaseModel):
    """Where a proposed sentence comes from: a material and its page or slide."""

    # a model often writes these names its own way; the first of each list is the one the tool's schema shows
    materialId: str = Field(min_length=1, max_length=36, validation_alias=AliasChoices("materialId", "material_id"))
    file: str = Field(max_length=200, validation_alias=AliasChoices("file", "file_name", "fileName"))
    locator: str = Field(max_length=40, validation_alias=AliasChoices("locator", "page_or_slide", "page"))


class DraftBase(BaseModel):
    """The draft fields PUT /courses/{id} needs besides the ones proposed; snapshotted when proposing."""

    title: str
    categoryId: str
    price: Decimal
    discountedPrice: Decimal | None = None
    isInSubscription: bool | None = None
    duration: int | None = None
    hasCertificate: bool | None = None
    certificateTitle: str | None = None


class CourseSummary(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    base: DraftBase
    description: str = Field(min_length=1, max_length=5000)
    outcomes: list[str] = Field(max_length=5)
    # set only when the instructor asked for a new course name
    newTitle: str | None = Field(default=None, min_length=5, max_length=255)
    aiContribution: str = Field(default="", max_length=300)
    sources: list[Source] = Field(default_factory=list, max_length=20)


class OutlineLesson(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    lessonType: Literal["VIDEO", "ARTICLE", "QUIZ", "ASSIGNMENT"] = Field(
        validation_alias=AliasChoices("lessonType", "lesson_type", "type"))


class OutlineSection(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    description: str | None = Field(default=None, max_length=1000)
    lessons: list[OutlineLesson] = Field(min_length=1, max_length=30)


class CourseOutline(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    sections: list[OutlineSection] = Field(min_length=1, max_length=20)
    aiContribution: str = Field(default="", max_length=300)
    sources: list[Source] = Field(default_factory=list, max_length=40)


def _cannot_edit(draft: dict[str, Any]) -> dict[str, Any] | None:
    """A course under review refuses every edit: say it before drawing a card nobody can approve."""
    if draft.get("publishStatus") != "WAITING_APPROVAL":
        return None
    return {"error": "COURSE_WAITING_APPROVAL: the course is waiting for review, so nothing in it can be edited. Tell the "
                     "instructor to withdraw the review request first, and propose nothing."}


def _base_of(draft: dict[str, Any]) -> DraftBase:
    return DraftBase(
        title=draft.get("title") or "", categoryId=(draft.get("category") or {}).get("id") or "",
        price=Decimal(str(draft.get("price") or 0)),
        discountedPrice=Decimal(str(draft["discountedPrice"])) if draft.get("discountedPrice") is not None else None,
        isInSubscription=draft.get("isInSubscription"), duration=draft.get("duration"),
        hasCertificate=draft.get("hasCertificate"), certificateTitle=draft.get("certificateTitle"),
    )


async def _update_summary(payload: CourseSummary, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    # PUT replaces the whole draft: if the price or category moved since the proposal, writing would undo that edit
    current = _base_of(await editable_or_published(client, token, payload.courseId))
    if (current.price, current.discountedPrice, current.categoryId) != (
            payload.base.price, payload.base.discountedPrice, payload.base.categoryId) or (
            payload.newTitle and current.title != payload.base.title):
        raise ToolHttpError(409, "DRAFT_CHANGED", "The course draft changed since this was proposed; propose again", False)
    body = {**payload.base.model_dump(mode="json"), "title": payload.newTitle or current.title or payload.base.title,
            "description": payload.description, "outcomes": payload.outcomes, "aiAssisted": True}
    await client.request(LEARNING, "PUT", f"/api/v1/courses/{payload.courseId}", token, json=body,
                         idempotency_key=idempotency_key)
    return {"courseId": payload.courseId, "updated": ["description", "outcomes", *(["title"] if payload.newTitle else [])]}


async def _add_outline(payload: CourseOutline, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    """Sections then lessons, in order; each create carries its own key, so a retried run makes nothing twice."""
    created = []
    for s_index, section in enumerate(payload.sections):
        made = await client.request(LEARNING, "POST", f"/api/v1/courses/{payload.courseId}/sections", token,
                                    json={"title": section.title, "description": section.description, "duration": 0,
                                          "aiAssisted": True},
                                    idempotency_key=f"{idempotency_key}:s{s_index}")
        lessons = []
        for l_index, lesson in enumerate(section.lessons):
            row = await client.request(
                LEARNING, "POST", f"/api/v1/courses/{payload.courseId}/sections/{made['id']}/lessons", token,
                json={"title": lesson.title, "duration": 0, "lessonType": lesson.lessonType, "isPreview": False,
                      "prerequisiteIds": [], "aiAssisted": True},
                idempotency_key=f"{idempotency_key}:l{s_index}.{l_index}")
            lessons.append(row.get("id"))
        created.append({"sectionId": made.get("id"), "lessonIds": lessons})
    return {"courseId": payload.courseId, "sections": created}


action_types.register(ActionType(
    id="course.update_summary", target_service="learning", payload_model=CourseSummary, approver_rule=ApproverRule.SELF,
    preview=lambda p: {**({"newTitle": p.newTitle, "currentTitle": p.base.title} if p.newTitle else {}), "description": p.description, "outcomes": p.outcomes, "aiContribution": p.aiContribution, "sources": [s.model_dump() for s in p.sources]},
    execute=_update_summary, supersede_group="course_summary",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated")],
))
action_types.register(ActionType(
    id="course.add_outline", target_service="learning", payload_model=CourseOutline, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"sections": [{"title": s.title, "lessons": [l.title for l in s.lessons],
                                     "lessonTypes": [l.lessonType for l in s.lessons]} for s in p.sections],
                       "lessonCount": sum(len(s.lessons) for s in p.sections),
                       "aiContribution": p.aiContribution, "sources": [s.model_dump() for s in p.sources]},
    execute=_add_outline, supersede_group="course_outline",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated",
                                            [i for s in result.get("sections", []) for i in s.get("lessonIds", []) if i])],
))


async def course_propose_summary(ctx: RunContext[AgentDeps], description: str, outcomes: list[str],
                                 sources: list[Source], ai_contribution: str = "", materials_only: bool = False,
                                 new_title: str = "") -> dict[str, Any]:
    """Propose a new course description and up to five outcomes, and a new course name when asked. Nothing changes until the instructor approves.

    Args:
        description: The full description, based on the brief, draft, available materials and permitted general knowledge.
        outcomes: One to five outcomes (empty only when renaming a course that has none), each at most 120 characters, each saying what the learner will be able to do, written wholly in the course's language.
        sources: For each claim taken from a material, its materialId, file name and locator from materials_search.
        ai_contribution: Briefly name the parts added from AI general knowledge in the instructor's language, or empty if none.
        materials_only: True when the instructor explicitly requires uploaded sources only.
        new_title: A new course name of 5 to 255 characters, only when the instructor asked to rename; else empty.
    """
    course_id = course_on_screen(ctx)
    evidence = _evidence(ctx.deps, sources, ai_contribution, materials_only)
    new_title = new_title.strip()
    if new_title and not 5 <= len(new_title) <= 255:
        raise ModelRetry("A course name has 5 to 255 characters.")
    if len(outcomes) > 5 or any(len(o) > 120 for o in outcomes):
        raise ModelRetry("Give one to five outcomes of at most 120 characters each.")
    draft = await editor_course(ctx, course_id)
    # a rename must not make up outcomes for a course that has none, nor drop the ones it has
    if not outcomes and (not new_title or draft.get("outcomes")):
        raise ModelRetry("Give one to five outcomes; to keep the current ones, pass them as they are.")
    refused = draft if "error" in draft else _cannot_edit(draft)
    if refused:
        return refused
    base = _base_of(draft)
    payload = {"courseId": course_id, "base": base.model_dump(mode="json"), "description": description,
               "outcomes": outcomes, **evidence}
    if new_title and new_title != base.title:
        payload["newTitle"] = new_title
    return await ctx.deps.propose("course.update_summary", payload)


async def course_propose_outline(ctx: RunContext[AgentDeps], sections: list[OutlineSection],
                                 sources: list[Source], ai_contribution: str = "", materials_only: bool = False) -> dict[str, Any]:
    """Propose new sections with their lessons, added after the current curriculum. Nothing is created until approved.

    Args:
        sections: In study order; each with a title, an optional description and its lessons (title and type).
        sources: The materials and locators the outline follows.
        ai_contribution: Briefly name the parts added from AI general knowledge in the instructor's language, or empty if none.
        materials_only: True when the instructor explicitly requires uploaded sources only.
    """
    course_id = course_on_screen(ctx)
    evidence = _evidence(ctx.deps, sources, ai_contribution, materials_only)
    draft = await editor_course(ctx, course_id)
    curriculum = await learning_get_draft_curriculum(ctx)
    refused = draft if "error" in draft else _cannot_edit(draft) or (curriculum if "error" in curriculum else None)
    if refused:
        return refused
    existing = {_same(lesson["title"]) for section in curriculum["sections"] for lesson in section["lessons"]}
    repeated = [lesson.title for section in sections for lesson in section.lessons if _same(lesson.title) in existing]
    if repeated:
        raise ModelRetry(f"The course already has these lessons: {', '.join(repeated[:10])}. This tool only adds, so they "
                         "would appear twice. Propose only what is new. To rename, move or delete what exists, tell the "
                         "instructor to do it in the course editor.")
    payload = {"courseId": course_id, "sections": [s.model_dump() for s in sections], **evidence}
    return await ctx.deps.propose("course.add_outline", payload)


def _same(title: str | None) -> str:
    return " ".join((title or "").casefold().split())


def _evidence(deps: AgentDeps, sources: list[Source], contribution: str, materials_only: bool) -> dict[str, Any]:
    contribution = contribution.strip()
    if materials_only and (not sources or contribution):
        raise ModelRetry("Use only matching materials. If insufficient, ask for the missing source instead of proposing.")
    if len(contribution) > 300:
        raise ModelRetry("Summarise the AI contribution in at most 300 characters.")
    verified = []
    for source in sources:
        name = deps.material_refs.get((source.materialId, source.locator))
        if name is None:
            raise ModelRetry("Cite only IDs and exact locators from materials_search this turn. Use an empty locator "
                             "when there is none. For general knowledge use sources=[] and describe ai_contribution.")
        verified.append({**source.model_dump(), "file": name[:200]})
    return {"sources": verified, "aiContribution": contribution}


toolset = FunctionToolset(
    [learning_get_course_draft, learning_get_draft_curriculum, learning_read_lesson, materials_search, course_propose_summary,
     course_propose_outline],
    id="instructor.course_author",
)

course_author = registry.register(
    Capability(
        id="instructor.course_author",
        persona=Persona.INSTRUCTOR,
        title="Draft the course summary and outline",
        description="Create or extend a course from scratch, including description, outcomes, chapters and lessons.",
        instructions=(
            "Read the course draft and curriculum. Prefer the instructor's brief, current draft and relevant materials. "
            "Search materials_search for relevant passages unless the instructor explicitly wants AI knowledge alone. "
            "If materials are missing, irrelevant or unavailable, proceed from the brief and general teaching knowledge. "
            "Never demand uploads by default. If the instructor explicitly requires only their documents, set "
            "materials_only=true and ask for missing evidence instead of filling gaps. Respect their latest clarification. "
            "If the course conflicts with their chosen direction, follow that direction for new content without "
            "changing old lessons. For the next chapter propose just one new section. Distinguish proposed topics "
            "from existing facts. Never invent credentials, guarantees, files or citations. Cite only passages used, "
            "using the exact locator inside brackets, or an empty locator if absent. For general knowledge use [] "
            "as sources unless real materials also contributed. Whenever using AI knowledge, even alongside files, "
            "fill ai_contribution and explicitly tell the instructor which parts are AI suggestions to review in "
            "their language before calling course_propose_summary or course_propose_outline. The instructor "
            "reviews and approves it in the panel, and can edit it there first. Check the draft curriculum first so "
            "an outline does not repeat sections that exist. To rename the course itself, pass new_title to "
            "course_propose_summary, keeping the description and outcomes that should stay. In ai_contribution list the "
            "added parts only, with no opening sentence. You can only add chapters and lessons: to rename, move or "
            "delete one that is already in the curriculum, say plainly that it is done in the course editor. Before you propose, if the goal, audience or size of the "
            "course is open, ask with ask_user (see your rules); the proposal itself is the approval step, so never "
            "describe the sections in text instead of proposing them. When the instructor attaches or names a lesson, read it "
            "with learning_read_lesson before answering. Quiz questions are not written here (an outline only adds the empty "
            "quiz lesson): tell them to ask for the quiz in this chat, naming the quiz lesson or the chapter."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({"course.update_summary", "course.add_outline"}),
        risk=RiskTier.MEDIUM,
    )
)
