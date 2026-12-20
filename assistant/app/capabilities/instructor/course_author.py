"""Draft the course summary and outline from the instructor's own materials; every change waits for approval."""

from decimal import Decimal
from typing import Any, Literal

from pydantic import AliasChoices, BaseModel, Field
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.agent.turns import called
from app.capabilities.instructor.common import (
    call_learning,
    course_on_screen,
    learning_get_course_draft,
    learning_get_draft_curriculum,
    materials_search,
)
from app.capabilities.instructor.lesson_content import learning_read_lesson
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
    sources: list[Source] = Field(default_factory=list, max_length=40)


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
    current = _base_of(await client.request(LEARNING, "GET", f"/api/v1/courses/{payload.courseId}/draft", token))
    if (current.price, current.discountedPrice, current.categoryId) != (
            payload.base.price, payload.base.discountedPrice, payload.base.categoryId):
        raise ToolHttpError(409, "DRAFT_CHANGED", "The course draft changed since this was proposed; propose again", False)
    body = {**payload.base.model_dump(mode="json"), "title": current.title or payload.base.title,
            "description": payload.description, "outcomes": payload.outcomes, "aiAssisted": True}
    await client.request(LEARNING, "PUT", f"/api/v1/courses/{payload.courseId}", token, json=body,
                         idempotency_key=idempotency_key)
    return {"courseId": payload.courseId, "updated": ["description", "outcomes"]}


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
    preview=lambda p: {"description": p.description, "outcomes": p.outcomes, "sources": [s.model_dump() for s in p.sources]},
    execute=_update_summary, supersede_group="course_summary",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated")],
))
action_types.register(ActionType(
    id="course.add_outline", target_service="learning", payload_model=CourseOutline, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"sections": [{"title": s.title, "lessons": [l.title for l in s.lessons]} for s in p.sections],
                       "lessonCount": sum(len(s.lessons) for s in p.sections),
                       "sources": [s.model_dump() for s in p.sources]},
    execute=_add_outline, supersede_group="course_outline",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated",
                                            [i for s in result.get("sections", []) for i in s.get("lessonIds", []) if i])],
))


async def course_propose_summary(ctx: RunContext[AgentDeps], description: str, outcomes: list[str],
                                 sources: list[Source]) -> dict[str, Any]:
    """Propose a new course description and up to five outcomes. Nothing changes until the instructor approves.

    Args:
        description: The full description, built only from the instructor's materials and existing draft.
        outcomes: One to five outcomes, each at most 120 characters, as "Learners will ..." statements.
        sources: For each claim taken from a material, its materialId, file name and locator from materials_search.
    """
    course_id = course_on_screen(ctx)
    if not 1 <= len(outcomes) <= 5 or any(len(o) > 120 for o in outcomes):
        raise ModelRetry("Give one to five outcomes of at most 120 characters each.")
    draft = await call_learning(ctx, "GET", f"/api/v1/courses/{course_id}/draft")
    if "error" in draft:
        return draft
    payload = {"courseId": course_id, "base": _base_of(draft).model_dump(mode="json"), "description": description,
               "outcomes": outcomes, "sources": [s.model_dump() for s in sources]}
    return await ctx.deps.propose("course.update_summary", payload)


async def course_propose_outline(ctx: RunContext[AgentDeps], sections: list[OutlineSection],
                                 sources: list[Source]) -> dict[str, Any]:
    """Propose new sections with their lessons, added after the current curriculum. Nothing is created until approved.

    Args:
        sections: In study order; each with a title, an optional description and its lessons (title and type).
        sources: The materials and locators the outline follows.
    """
    course_id = course_on_screen(ctx)
    payload = {"courseId": course_id, "sections": [s.model_dump() for s in sections], "sources": [s.model_dump() for s in sources]}
    return await ctx.deps.propose("course.add_outline", payload)


def _grounded(turn, deps) -> str | None:
    """A summary or outline is built from the materials, never from what the model already knows."""
    if called(turn, {"course_propose_summary", "course_propose_outline"}) and not called(turn, {"materials_search"}):
        return "Search the instructor's materials with materials_search before proposing, and cite them in sources."
    return None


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
        description="Write the description, outcomes and a section and lesson outline from the instructor's own files.",
        instructions=(
            "The instructor's files are already uploaded: always search them with materials_search before asking for "
            "anything, and search in the course's language as well as the request's. "
            "Work only from the instructor's materials (materials_search) and the existing draft. Never add facts, "
            "claims or topics the materials do not contain; if they are thin, say what is missing and ask. Keep the "
            "instructor's voice and language. Every sentence drawn from a material goes into sources with its file "
            "and page or slide. End by proposing with course_propose_summary or course_propose_outline; the instructor "
            "reviews and approves it in the panel, and can edit it there first. Check the draft curriculum first so "
            "an outline does not repeat sections that exist. Before you propose, if the goal, audience or size of the "
            "course is open, ask with ask_user (see your rules); the proposal itself is the approval step, so never "
            "describe the sections in text instead of proposing them. When the instructor attaches or names a lesson, read it "
            "with learning_read_lesson before answering."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({"course.update_summary", "course.add_outline"}),
        risk=RiskTier.MEDIUM,
        completion_check=_grounded,
    )
)
