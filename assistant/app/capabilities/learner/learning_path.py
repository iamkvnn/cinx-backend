from typing import Any

from pydantic import BaseModel, Field, model_validator
from pydantic_ai import FunctionToolset, ModelRetry, RunContext
from pydantic_ai.messages import ModelMessage

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.turns import succeeded, returned
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.learner.catalog_tools import learning_get_course_curriculum, learning_search_courses
from app.capabilities.learner.profile import learner_get_profile
from app.core.config import settings
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


MAX_PHASES = 8
MIN_PHASES = 3


class LearningPathItem(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    lessonId: str = Field(min_length=1, max_length=64)
    # the named phase this lesson belongs to ("Nền tảng React"); consecutive lessons share one
    phase: str | None = Field(default=None, min_length=1, max_length=60)


def phase_runs(items: list[LearningPathItem]) -> list[str]:
    """The phases in path order, one entry per run of consecutive lessons."""
    runs: list[str] = []
    for item in items:
        if item.phase and (not runs or runs[-1] != item.phase):
            runs.append(item.phase)
    return runs


class LearningPathCreate(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    description: str | None = Field(default=None, max_length=2000)
    items: list[LearningPathItem] = Field(default_factory=list, max_length=200)
    # the phase names the agent announced before filling them; cleared once every one has lessons
    outline: list[str] | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def _phases_whole(self) -> "LearningPathCreate":
        """A draft has no phases (a learner's own, from a template) or a phase on every lesson, each phase one run."""
        if not self.items and not self.outline:
            raise ValueError("a draft needs lessons")
        if self.outline and len(set(self.outline)) != len(self.outline):
            raise ValueError("the outline names each phase once")
        named = [item for item in self.items if item.phase]
        if self.outline and any(item.phase not in self.outline for item in self.items):
            raise ValueError("while the path is built every lesson belongs to a phase of the outline")
        if not named:
            return self
        if len(named) != len(self.items):
            raise ValueError("every lesson needs a phase once one has a phase")
        runs = phase_runs(self.items)
        if len(runs) != len(set(runs)):
            raise ValueError("each phase must be one run of consecutive lessons")
        return self


def _check_phases(items: list[LearningPathItem]) -> None:
    """A change keeps every lesson in a named phase; how many phases is the learner's call. Only a new draft the
    assistant composes is held to 3 to 8 (learning_path_start)."""
    runs = phase_runs(items)
    if any(not item.phase for item in items):
        raise ModelRetry("Give every lesson a phase: a short name of the stage it belongs to, in the learner's language.")
    if len(runs) != len(set(runs)):
        raise ModelRetry("Each phase must be one block of consecutive lessons; do not return to an earlier phase.")


def _preview(payload: LearningPathCreate) -> dict[str, Any]:
    return {
        "title": payload.title,
        "description": payload.description,
        "lessonCount": len(payload.items),
        "phaseCount": len(payload.outline) if payload.outline else len(phase_runs(payload.items)),
        "courseIds": list(dict.fromkeys(item.courseId for item in payload.items)),
        **({"outline": payload.outline} if payload.outline else {}),
    }


def _unfinished(payload: dict[str, Any]) -> str | None:
    outline = payload.get("outline")
    return f"The path is still being built ({len(outline)} phases announced, not all filled)" if outline else None


async def _create(payload: LearningPathCreate, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    body = {
        "title": payload.title,
        "description": payload.description,
        "items": [{**item.model_dump(), "orderIndex": index + 1} for index, item in enumerate(payload.items)],
    }
    path = await client.request(LEARNING, "POST", "/api/v1/learning/paths", token, json=body, idempotency_key=idempotency_key)
    return {
        "learningPathId": path.get("id"),
        "status": path.get("status"),
        "url": f"{settings.WEB_APP_BASE_URL.rstrip('/')}/learning-paths/{path.get('id')}",
    }


class LearningPathReplace(LearningPathCreate):
    pathId: str = Field(min_length=1, max_length=64)
    # the path's lessons when the change was proposed: what is new is marked once it is approved
    previousLessonIds: list[str] = Field(default_factory=list, max_length=400)


def _replace_preview(payload: LearningPathReplace) -> dict[str, Any]:
    return {
        **_preview(payload),
        "learningPathId": payload.pathId,
        # Learning's rule: a course new to the path that the learner does not own goes to the cart.
        "note": "Courses you do not own yet are added to your cart, and the path waits for payment.",
    }


async def _replace(payload: LearningPathReplace, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    body = {
        "title": payload.title,
        "description": payload.description,
        "items": [{**item.model_dump(), "orderIndex": index + 1} for index, item in enumerate(payload.items)],
    }
    # PUT replaces the items; repeating the same body changes nothing, so a retried call is safe.
    path = await client.request(LEARNING, "PUT", f"/api/v1/learning/paths/{payload.pathId}/items", token,
                                json=body, idempotency_key=idempotency_key)
    return {
        "learningPathId": path.get("id"),
        "status": path.get("status"),
        "url": f"{settings.WEB_APP_BASE_URL.rstrip('/')}/learning-paths/{path.get('id')}",
    }


action_types.register(
    ActionType(
        id="learning_path.create",
        target_service="learning",
        payload_model=LearningPathCreate,
        approver_rule=ApproverRule.SELF,
        preview=_preview,
        execute=_create,
        supersede_group="learning_path",
        # a new path is new as a whole; its page has its own "just created" state
        changes=lambda payload, result: [change("learning_path", result.get("learningPathId"), "created")],
        ready=_unfinished,
    )
)
action_types.register(
    ActionType(
        id="learning_path.replace_items",
        target_service="learning",
        payload_model=LearningPathReplace,
        approver_rule=ApproverRule.SELF,
        preview=_replace_preview,
        execute=_replace,
        supersede_group="learning_path",
        changes=lambda payload, result: [change(
            "learning_path", result.get("learningPathId"), "updated",
            [i["lessonId"] for i in payload.get("items", []) if i["lessonId"] not in set(payload.get("previousLessonIds") or [])],
        )],
    )
)


async def learning_get_my_paths(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The learner's own learning paths with their lessons in order, to review or change one."""
    try:
        paths = await ctx.deps.client.request(LEARNING, "GET", "/api/v1/learning/paths", ctx.deps.user.token)
    except ToolHttpError as exc:
        raise ModelRetry(exc.for_model()) from exc
    return {
        "paths": [
            {
                "pathId": path.get("id"),
                "title": path.get("title"),
                "status": path.get("status"),
                "progress": path.get("currentProgress"),
                "items": [
                    {"courseId": item.get("courseId"), "lessonId": item.get("lessonId"), "phase": item.get("phase"),
                     "lessonTitle": item.get("lessonTitle"), "courseTitle": item.get("courseTitle"),
                     "completed": item.get("isCompleted")}
                    for item in sorted(path.get("items") or [], key=lambda i: i.get("orderIndex") or 0)
                ],
            }
            for path in paths or []
        ]
    }


async def learning_path_propose_changes(
    ctx: RunContext[AgentDeps],
    path_id: str,
    items: list[LearningPathItem],
    title: str | None = None,
    description: str | None = None,
) -> dict[str, Any]:
    """Prepare new lessons for one of the learner's existing paths; nothing changes until they approve.

    Args:
        path_id: A pathId from learning_get_my_paths, status ACTIVE or PENDING_PAYMENT.
        items: The complete new list of lessons in study order, kept lessons included, each with its phase.
        title: A new title, only if the learner asked to rename it.
        description: A new description, only if it should change.
    """
    mine = {p["pathId"]: p for p in (await learning_get_my_paths(ctx))["paths"]}
    path = mine.get(path_id)
    if path is None:
        raise ModelRetry(f"Path {path_id} is not one of this learner's paths. Use a pathId from learning_get_my_paths.")
    if path["status"] not in {"ACTIVE", "PENDING_PAYMENT"}:
        raise ModelRetry(f"Path {path_id} is {path['status']}; only ACTIVE or PENDING_PAYMENT paths can change.")
    _check_phases(items)
    await _check_lessons_exist(ctx, items)
    payload = {"pathId": path_id, "title": title or path["title"], "description": description,
               "items": [item.model_dump() for item in items],
               "previousLessonIds": [item["lessonId"] for item in path["items"]]}
    return await ctx.deps.propose("learning_path.replace_items", payload)


PATH_DRAFT = frozenset({"learning_path.create"})


def _remaining(outline: list[str], items: list[dict[str, Any]]) -> list[str]:
    filled = {item.get("phase") for item in items}
    return [name for name in outline if name not in filled]


def _next_step(remaining: list[str]) -> str:
    if remaining:
        return (f"Saved. Phases still empty: {', '.join(remaining)}. Call learning_path_add_phase for "
                f"'{remaining[0]}' next. The learner sees each phase as it is added; nothing is approved yet.")
    return ("All phases are filled. Tell the learner the draft is ready to review and approve in the workspace, "
            "in one or two sentences.")


async def learning_path_start(
    ctx: RunContext[AgentDeps],
    title: str,
    phases: list[str],
    description: str | None = None,
) -> dict[str, Any]:
    """Start the learner's path draft with its named phases, then fill them one by one with learning_path_add_phase.

    Call it again to rename, reorder, add or drop phases of the draft; phases whose name stays keep their lessons.

    Args:
        title: A short name for the path.
        phases: Phase names in study order, short, in the learner's language: 3 to 8 for a new draft, any number
            when the learner changes one.
        description: One or two sentences on what the path achieves.
    """
    names = [name.strip() for name in phases if name and name.strip()]
    if len(names) != len(set(names)):
        raise ModelRetry("Give each phase a different name.")
    if not names or any(len(name) > 60 for name in names):
        raise ModelRetry("Name at least one phase, each at most 60 characters.")
    if ctx.deps.find_draft is None or ctx.deps.revise_draft is None:
        raise ModelRetry("Drafts cannot be built here.")
    current, carried = await _working_draft(ctx)
    if current is None:
        if not MIN_PHASES <= len(names) <= MAX_PHASES:
            raise ModelRetry(f"Name {MIN_PHASES} to {MAX_PHASES} phases for a new path; you gave {len(names)}.")
        payload = {"title": title, "description": description, "items": [], "outline": names}
        proposed = await ctx.deps.propose("learning_path.create", payload)
        draft_id, op, remaining = proposed["pendingAction"]["id"], "created", names
        out: dict[str, Any] = proposed
    else:
        kept = [item for item in current["payload"].get("items", []) if item.get("phase") in names]
        kept.sort(key=lambda item: names.index(item["phase"]))
        remaining = _remaining(names, kept)
        payload = {"title": title, "description": description, "items": kept, "outline": names if remaining else None}
        revised = await _revise(ctx, current["id"], payload)
        draft_id, op = revised["id"], "created" if carried else "updated"
        out = carried or {"status": "DRAFT_UPDATED"}
    return {**out, "note": _next_step(remaining), "remainingPhases": remaining,
            "changed": [change("path_draft", draft_id, op)]}


async def learning_path_add_phase(
    ctx: RunContext[AgentDeps],
    phase: str,
    items: list[LearningPathItem],
) -> dict[str, Any]:
    """Fill one phase of the path draft with its lessons, in study order; a phase that has lessons is replaced.

    Args:
        phase: The phase name exactly as given to learning_path_start.
        items: The lessons of this phase in order, each a courseId and lessonId from learning_get_course_curriculum.
    """
    current, carried = await _working_draft(ctx) if ctx.deps.find_draft else (None, None)
    if current is None:
        raise ModelRetry("There is no draft yet. Call learning_path_start with the phase names first.")
    existing = current["payload"].get("items", [])
    names = current["payload"].get("outline") or phase_runs([LearningPathItem(**item) for item in existing])
    if phase not in names:
        raise ModelRetry(f"'{phase}' is not a phase of this draft. Use one of: {', '.join(names)}.")
    if not items:
        raise ModelRetry("Give the phase at least one lesson.")
    elsewhere = {item["lessonId"]: item.get("phase") for item in existing if item.get("phase") != phase}
    clash = [item.lessonId for item in items if item.lessonId in elsewhere]
    if clash or len({item.lessonId for item in items}) != len(items):
        raise ModelRetry(f"Each lesson belongs to one phase only; already used: {', '.join(clash[:5]) or 'a repeat'}.")
    await _check_lessons_exist(ctx, items)
    added = [{**item.model_dump(), "phase": phase} for item in items]
    ordered = [row for name in names for row in (added if name == phase else
                                                  [i for i in existing if i.get("phase") == name])]
    remaining = _remaining(names, ordered)
    payload = {"title": current["payload"]["title"], "description": current["payload"].get("description"),
               "items": ordered, "outline": names if remaining else None}
    revised = await _revise(ctx, current["id"], payload)
    return {**(carried or {"status": "DRAFT_UPDATED"}), "note": _next_step(remaining), "remainingPhases": remaining,
            "changed": [change("path_draft", revised["id"], "created" if carried else "updated",
                               [item.lessonId for item in items])]}


async def _working_draft(ctx: RunContext[AgentDeps]) -> tuple[dict[str, Any] | None, dict[str, Any] | None]:
    """The pending draft to change, or a new one carried over from the session's last draft that was not saved
    (refused at approval, rejected, expired), with the proposal that made it; (None, None) when there is neither."""
    current = await ctx.deps.find_draft(PATH_DRAFT)
    if current is not None:
        return current, None
    earlier = await ctx.deps.find_draft(PATH_DRAFT, pending=False)
    # a saved path is changed through learning_path_propose_changes, not by drafting it again
    if earlier is None or earlier["status"] == "EXECUTED":
        return None, None
    payload = {key: earlier["payload"].get(key) for key in ("title", "description", "items", "outline")}
    proposed = await ctx.deps.propose("learning_path.create", payload)
    return {"id": proposed["pendingAction"]["id"], "payload": payload}, proposed


async def _revise(ctx: RunContext[AgentDeps], draft_id: str, payload: dict[str, Any]) -> dict[str, Any]:
    try:
        return await ctx.deps.revise_draft(draft_id, payload)
    except ValueError as exc:
        raise ModelRetry(f"The draft was not saved: {exc}") from exc


async def _check_lessons_exist(ctx: RunContext[AgentDeps], items: list[LearningPathItem]) -> None:
    """Reject ids the model made up before the learner is asked to approve them."""
    known: dict[str, set[str]] = {}
    for course_id in dict.fromkeys(item.courseId for item in items):
        curriculum = await learning_get_course_curriculum(ctx, course_id)
        known[course_id] = {lesson["lessonId"] for section in curriculum["sections"] for lesson in section["lessons"]}
    unknown = [f"{item.courseId}/{item.lessonId}" for item in items if item.lessonId not in known.get(item.courseId, set())]
    if unknown:
        raise ModelRetry(
            f"These lessons are not in their course: {', '.join(unknown[:10])}. "
            "Use only lessonIds returned by learning_get_course_curriculum."
        )


def _build_finished(turn: list[ModelMessage], deps: AgentDeps) -> str | None:
    """A turn that read lessons ends with a draft, and a draft it started ends with every phase filled; a turn that
    only changed a phase is not made to fill the others."""
    proposed = succeeded(turn, "learning_path_propose_changes") or succeeded(turn, "learning_path_start")
    if not proposed:
        if not succeeded(turn, "learning_get_course_curriculum"):
            return None
        return ("You read the lessons but did not start the draft. Call learning_path_start with the phase names, then "
                "learning_path_add_phase for each phase; the learner approves it in the workspace.")
    remaining = _last_remaining(turn) if succeeded(turn, "learning_path_start") else []
    if remaining:
        return f"The draft still has empty phases: {', '.join(remaining)}. Call learning_path_add_phase for '{remaining[0]}'."
    return None


def _last_remaining(turn: list[ModelMessage]) -> list[str]:
    """The phases still empty after the turn's latest successful start or add_phase."""
    for message in reversed(turn):
        for part in reversed(message.parts):
            if returned(part) and part.tool_name in {"learning_path_start", "learning_path_add_phase"}:
                content = part.content if isinstance(part.content, dict) else {}
                return list(content.get("remainingPhases") or [])
    return []


toolset = FunctionToolset(
    [learning_search_courses, learning_get_course_curriculum, learning_path_start, learning_path_add_phase,
     learning_get_my_paths, learning_path_propose_changes, learner_get_profile],
    id="learner.learning_path",
)

learning_path = registry.register(
    Capability(
        id="learner.learning_path",
        examples=("lập lộ trình học", "lập cho mình lộ trình học cho người mới", "tạo lộ trình học một chủ đề",
                  "kế hoạch học để trở thành", "build me a learning path", "mở lộ trình của mình",
                  "lộ trình của mình tới đâu rồi", "sửa lộ trình học", "thêm bài vào lộ trình",
                  "show my learning path", "roadmap to become",
                  "lập lộ trình tối đa 3 khoá dưới 1 triệu", "xếp lộ trình vừa ngân sách của mình"),
        persona=Persona.LEARNER,
        title="Plan a learning path",
        description="Build or change an ordered path of lessons toward a goal, saved after the learner approves; open the "
                    "learner's path and say where they are in it and how many lessons are left. "
                    "Not the weekly schedule of when to study.",
        instructions=(
            "Before anything else, call share_plan with three or four short steps in the learner's language (what you will "
            "read, search, build and offer), so the learner sees the plan while you work. "
            "If the learner did not give their goal or level, read learner_get_profile first and use what it says; "
            "never recite it back, and respect it when personalization is off. "
            "Ask only if the goal itself is still unclear. If no level is known, plan for a beginner and say so. Search "
            "courses and read the curriculum of the ones you choose. Then call learning_path_start with the title and 3 to 8 "
            "phase names from foundations to advanced (short, in the learner's language), and fill each phase in order with "
            "learning_path_add_phase (its lessons in study order; lessons of several courses may share a phase). The learner "
            "watches the phases fill and approves the draft in the workspace; offer it with share_link only once the "
            "last phase is filled. To change the draft, call "
            "learning_path_add_phase again for the phase that changes, or learning_path_start to rename, reorder or drop "
            "phases. When the learner says they already know a topic, drop every phase and lesson that teaches it, not only "
            "the phase with that name. Once there is a draft, 'this path' means the draft; a question about it is answered "
            "from the conversation, without calling a tool that writes. For a question about the path they already follow, "
            "read learning_get_my_paths once and answer from it: the next lesson is the first one not completed. To change "
            "a path the learner already has, read it with learning_get_my_paths and call "
            "learning_path_propose_changes with the complete new lesson list. The 3 to 8 phases are for a new path only: "
            "when the learner changes a draft or a path, keep the phases that still have lessons, drop the emptied ones, "
            "and never regroup just to reach a number."
        ),
        toolset=toolset,
        placements=frozenset({Placement.HOME.value, Placement.COURSE_PAGE.value, Placement.LEARNING_PATH.value}),
        action_types=frozenset({"learning_path.create", "learning_path.replace_items"}),
        risk=RiskTier.LOW,
        daily_quota=30,
        eval_suite="evals/capabilities/learner_learning_path",
        completion_check=_build_finished,
        # one call per phase after the searches and curricula: more steps and time than a question
        max_model_requests=30,
        max_tool_calls=50,
        deadline_seconds=420.0,
    )
)
