import asyncio
from typing import Annotated, Any, Literal

from pydantic import BaseModel, Field, ValidationError, model_validator
from pydantic_ai import FunctionToolset, ModelRetry, RunContext
from pydantic_ai.messages import ModelMessage

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.agent.turns import called, this_turn, returned
from app.capabilities.learner.catalog_tools import learning_get_course_curriculum
from app.capabilities.learner.learning_path import learning_get_my_paths
from app.capabilities.learner.profile import learner_get_profile
from app.core.config import settings
from app.llm.gateway import ModelTier
from app.tools.http import LEARNING, ServiceClient, ToolHttpError

STUDY_PLAN = "/api/v1/learning/study-plan"


async def learning_get_my_learning_overview(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """The learner's courses with progress and the next lesson, this week's study plan, today's goals and streak."""
    calls = {
        "courses": "/api/v1/learning/my-courses",
        "plan": STUDY_PLAN,
        "goals": "/api/v1/learning/daily-goals",
        "streak": "/api/v1/learning/streaks/me",
    }
    results = await asyncio.gather(
        *(ctx.deps.client.request(LEARNING, "GET", path, ctx.deps.user.token) for path in calls.values()),
        return_exceptions=True,
    )
    data = dict(zip(calls, results))
    # Learning answers 404 when the learner has no plan yet: that is an answer, not an outage.
    if isinstance(data["plan"], ToolHttpError) and data["plan"].status == 404:
        data["plan"] = None
    unavailable = [name for name, value in data.items() if isinstance(value, ToolHttpError)]
    for name, value in data.items():
        if isinstance(value, Exception) and not isinstance(value, ToolHttpError):
            raise value
    return {
        "courses": _courses(data["courses"]) if "courses" not in unavailable else None,
        "studyPlan": _plan(data["plan"]) if "plan" not in unavailable else None,
        "todayGoals": _goals(data["goals"]) if "goals" not in unavailable else None,
        "streak": _streak(data["streak"]) if "streak" not in unavailable else None,
        # Part of the picture is missing: say so rather than read silence as no progress.
        "unavailable": unavailable,
    }


def _courses(courses: list | None) -> list[dict]:
    return [
        {
            "courseId": c.get("courseId"), "title": c.get("title"),
            "done": f"{c.get('completedItems', 0)}/{c.get('totalItems', 0)}", "completed": c.get("completed"),
            "avgScore": c.get("avgScore"), "lastActivityAt": c.get("lastActivityAt"),
            "next": {"lessonId": (c.get("next") or {}).get("lessonId"),
                     "lessonTitle": (c.get("next") or {}).get("lessonTitle")} if c.get("next") else None,
        }
        for c in (courses or [])[:20]
    ]


def _plan(plan: dict | None) -> dict | None:
    if not plan:
        return None
    today = plan.get("today")
    days = (plan.get("week") or {}).get("days") or []
    return {
        "source": plan.get("source"), "pathTitle": plan.get("pathTitle"),
        "courses": [{"courseId": c.get("courseId"), "title": c.get("title")} for c in (plan.get("courses") or [])[:12]],
        "freeDays": plan.get("freeDays"), "minutesPerDay": plan.get("minutesPerDay"),
        "today": today, "finishDate": plan.get("finishDate"), "baselineFinishDate": plan.get("baselineFinishDate"),
        "remainingLessons": plan.get("remainingLessons"), "remainingMinutes": plan.get("remainingMinutes"),
        "week": [
            {"date": d.get("date"), "dayOff": d.get("dayOff"), "capacityMinutes": d.get("capacityMinutes"),
             "sessions": [{"courseId": s.get("courseId"), "courseTitle": s.get("courseTitle"),
                           "lessonId": s.get("lessonId"), "lessonTitle": s.get("lessonTitle"),
                           "minutes": s.get("minutes"), "done": s.get("status") == "DONE"}
                          for s in (d.get("sessions") or [])[:8]]}
            for d in days
        ],
    }


def _goals(goals: list | None) -> list[dict]:
    return [{"type": g.get("goalType"), "target": g.get("targetValue"), "current": g.get("currentValue"),
             "completed": g.get("isCompleted")} for g in goals or []]


def _streak(streak: dict | None) -> dict | None:
    if not streak:
        return None
    return {"current": streak.get("currentStreak"), "best": streak.get("highestStreak"),
            "lastActiveOn": streak.get("lastActivityDate")}


def _lessons_read(turn: list[ModelMessage]) -> dict[tuple[str, str], dict[str, Any]]:
    """(courseId, lessonId) -> titles, for every lesson an overview or curriculum returned in this turn."""
    found: dict[tuple[str, str], dict[str, Any]] = {}
    course_titles: dict[str, str] = {}
    curricula: list[dict] = []
    for message in turn:
        for part in message.parts:
            if not returned(part) or not isinstance(part.content, dict):
                continue
            if part.tool_name == "learning_get_course_curriculum":
                curricula.append(part.content)
            if part.tool_name != "learning_get_my_learning_overview":
                continue
            for course in part.content.get("courses") or []:
                course_titles[course.get("courseId")] = course.get("title")
                if course.get("next"):
                    found[(course.get("courseId"), course["next"].get("lessonId"))] = {
                        "courseTitle": course.get("title"), "lessonTitle": course["next"].get("lessonTitle")}
            for day in (part.content.get("studyPlan") or {}).get("week") or []:
                for session in day.get("sessions") or []:
                    found.setdefault((session.get("courseId"), session.get("lessonId")), {
                        "courseTitle": session.get("courseTitle"), "lessonTitle": session.get("lessonTitle")})
    for curriculum in curricula:
        course_id = curriculum.get("courseId")
        for section in curriculum.get("sections") or []:
            for lesson in section.get("lessons") or []:
                found.setdefault((course_id, lesson.get("lessonId")), {
                    "courseTitle": course_titles.get(course_id), "lessonTitle": lesson.get("title")})
    return found


async def coach_suggest_lesson(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    """Give the learner a button that opens the lesson you recommend. Call it once, at the end.

    Args:
        course_id: The courseId of that lesson, as learning_get_my_learning_overview returned it.
        lesson_id: A course's next lessonId or a planned session's lessonId from the overview, or one from
            learning_get_course_curriculum.
    """
    lesson = _lessons_read(this_turn(ctx.messages)).get((course_id, lesson_id))
    if lesson is None:
        raise ModelRetry(
            f"{course_id}/{lesson_id} is not a lesson you read in this turn. Use a courseId and lessonId exactly as "
            "learning_get_my_learning_overview or learning_get_course_curriculum returned them."
        )
    return {
        "status": "LESSON_SUGGESTION",
        "suggestion": {"courseId": course_id, "lessonId": lesson_id, **lesson},
        "note": "The learner now sees a button that opens this lesson; name it in your answer, without a link.",
    }


Weekday = Annotated[int, Field(ge=1, le=7)]


class StudyPlanSettings(BaseModel):
    """Learning's UpsertStudyPlanRequest: the body of PUT /study-plan."""

    source: Literal["PATH", "COURSES"]
    courseIds: list[Annotated[str, Field(min_length=1, max_length=64)]] = Field(default_factory=list, max_length=12)
    freeDays: list[Weekday] = Field(min_length=1, max_length=7)
    minutesPerDay: int = Field(ge=15, le=120)

    @model_validator(mode="after")
    def _normalized(self):
        if self.source == "COURSES" and not self.courseIds:
            raise ValueError("source COURSES needs 1 to 12 courseIds")
        # learning ignores courseIds for PATH; dropping them keeps the preview honest
        self.courseIds = list(dict.fromkeys(self.courseIds)) if self.source == "COURSES" else []
        self.freeDays = sorted(set(self.freeDays))
        return self


class PlanCourse(BaseModel):
    courseId: str = Field(max_length=64)
    title: str | None = Field(default=None, max_length=300)


class PlanSnapshot(BaseModel):
    source: str | None = None
    pathTitle: str | None = Field(default=None, max_length=300)
    courses: list[PlanCourse] = Field(default_factory=list, max_length=12)
    freeDays: list[int] = Field(default_factory=list, max_length=7)
    minutesPerDay: int | None = None
    finishDate: str | None = None


class StudyPlanReplace(StudyPlanSettings):
    """The new settings, plus what the approval card compares them with; only the settings are sent."""

    current: PlanSnapshot | None = None
    courses: list[PlanCourse] = Field(default_factory=list, max_length=12)
    estimatedFinishDate: str | None = None


def _plan_preview(payload: StudyPlanReplace) -> dict[str, Any]:
    titles = {course.courseId: course.title for course in payload.courses}
    return {
        "current": payload.current.model_dump() if payload.current else None,
        "proposed": {
            "source": payload.source,
            "courses": [{"courseId": course_id, "title": titles.get(course_id)} for course_id in payload.courseIds],
            "freeDays": payload.freeDays,
            "minutesPerDay": payload.minutesPerDay,
            "finishDate": payload.estimatedFinishDate,
        },
        # Learning re-plans from today and moves the baseline, so days already behind stop counting.
        "resetsBaseline": payload.current is not None,
        "note": ("Approving replaces the current plan and restarts it from today; lateness is then measured "
                 "against the new finish date.") if payload.current else "Approving creates the plan from today.",
    }


async def _put_plan(payload: StudyPlanReplace, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    body = payload.model_dump(include={"source", "courseIds", "freeDays", "minutesPerDay"})
    # PUT replaces the whole plan; repeating the same body leaves the same plan, so a retried call is safe.
    plan = await client.request(LEARNING, "PUT", STUDY_PLAN, token, json=body, idempotency_key=idempotency_key) or {}
    return {
        "finishDate": plan.get("finishDate"),
        "remainingLessons": plan.get("remainingLessons"),
        "url": f"{settings.WEB_APP_BASE_URL.rstrip('/')}/",
    }


action_types.register(
    ActionType(
        id="study_plan.replace",
        target_service="learning",
        payload_model=StudyPlanReplace,
        approver_rule=ApproverRule.SELF,
        preview=_plan_preview,
        execute=_put_plan,
        supersede_group="study_plan",
        # the learner has one plan; "me" names it
        changes=lambda payload, result: [change("study_plan", "me", "updated")],
    )
)


async def study_plan_propose(
    ctx: RunContext[AgentDeps],
    source: Literal["PATH", "COURSES"],
    free_days: list[int],
    minutes_per_day: int,
    course_ids: list[str] | None = None,
) -> dict[str, Any]:
    """Prepare a study plan for the learner to approve. Their current plan changes only once they approve.

    Args:
        source: PATH schedules the learner's active learning path; COURSES schedules course_ids in this order.
        free_days: ISO weekdays the learner can study, 1 = Monday ... 7 = Sunday.
        minutes_per_day: Study time on each free day, 15 to 120.
        course_ids: For COURSES, 1 to 12 courseIds from the overview's courses, in learning order.
    """
    try:
        wanted = StudyPlanSettings(source=source, courseIds=course_ids or [], freeDays=free_days,
                                   minutesPerDay=minutes_per_day)
    except ValidationError as exc:
        problems = "; ".join(f"{'.'.join(map(str, e['loc'])) or 'plan'}: {e['msg']}" for e in exc.errors())
        raise ModelRetry(f"Invalid study plan: {problems}.") from exc
    # without the current plan the card could not warn that it is replaced, so its failure stops the proposal
    current, owned = await asyncio.gather(_get_or_none(ctx, STUDY_PLAN),
                                          _get_or_none(ctx, "/api/v1/learning/my-courses", titles_only=True))
    try:
        # learning's own checks (owned courses, an active path) run here, before the learner is asked
        estimate = await ctx.deps.client.request(LEARNING, "POST", f"{STUDY_PLAN}/preview", ctx.deps.user.token,
                                                 json=wanted.model_dump())
    except ToolHttpError as exc:
        if not exc.retryable:
            raise ModelRetry(exc.for_model()) from exc
        estimate = None
    titles = {c.get("courseId"): c.get("title") for c in [*(owned or []), *((current or {}).get("courses") or [])]}
    payload = {
        **wanted.model_dump(),
        "current": _snapshot(current) if current else None,
        "courses": [{"courseId": course_id, "title": titles.get(course_id)} for course_id in wanted.courseIds],
        "estimatedFinishDate": (estimate or {}).get("finishDate"),
    }
    return await ctx.deps.propose("study_plan.replace", payload)


async def _get_or_none(ctx: RunContext[AgentDeps], path: str, titles_only: bool = False) -> Any:
    """None on 404; other failures stop the tool unless the data only adds course titles."""
    try:
        return await ctx.deps.client.request(LEARNING, "GET", path, ctx.deps.user.token)
    except ToolHttpError as exc:
        if exc.status == 404 or titles_only:
            return None
        raise ModelRetry(exc.for_model()) from exc


def _snapshot(plan: dict) -> dict[str, Any]:
    return {
        "source": plan.get("source"), "pathTitle": plan.get("pathTitle"),
        "courses": [{"courseId": c.get("courseId"), "title": c.get("title")} for c in (plan.get("courses") or [])[:12]],
        "freeDays": plan.get("freeDays") or [], "minutesPerDay": plan.get("minutesPerDay"),
        "finishDate": plan.get("finishDate"),
    }


def _looked_before_advising(turn, deps) -> str | None:
    if called(turn, {"learning_get_my_learning_overview"}):
        return None
    return "Read the learner's progress with learning_get_my_learning_overview before advising."


toolset = FunctionToolset(
    [learning_get_my_learning_overview, learning_get_course_curriculum, coach_suggest_lesson, study_plan_propose,
     learner_get_profile, learning_get_my_paths],
    id="learner.progress_coach",
)

progress_coach = registry.register(
    Capability(
        id="learner.progress_coach",
        examples=("tiến độ học tuần này", "hôm nay nên học gì", "how am I doing", "đặt lịch học trong tuần",
                  "mình bị chậm so với kế hoạch", "chuỗi ngày học", "lấy lại động lực học", "what to study today"),
        persona=Persona.LEARNER,
        title="Coach my progress",
        description="Say what to study today or which lesson to open next, how the week is going and how to get "
                    "back on track, from real progress; "
                    "set up or change the weekly study schedule (free days, minutes a day).",
        instructions=(
            "Base advice only on the overview. Lead with one concrete next step: the lesson to open now and why. "
            "Then, briefly, how the week and goals stand. Encourage without flattery; if they fell behind, suggest a "
            "smaller realistic step instead of more pressure. Use the learner's own course and lesson names. If part of "
            "the overview is unavailable, say which and work with the rest. Finish by calling coach_suggest_lesson with "
            "the lesson you recommended, so the learner gets a button that opens it. studyPlan null while 'plan' is not "
            "unavailable means the learner has no plan yet. Call study_plan_propose only when the learner asks for a "
            "plan or schedule, or has none and wants help keeping a rhythm. If they did not say which days or how long, "
            "keep their current plan's days and minutes; with no plan, read learner_get_profile and use its "
            "minutesPerDay, else Monday to Friday and 30 minutes, and say they can change it. Tell them it waits for "
            "their approval and that approving replaces the current plan and restarts it from today. When the "
            "learner's goal or level would change the advice (why this step matters, how big a step to take), read "
            "learner_get_profile; never recite the profile back, and respect it when it says personalization is off. "
            "Where they are in their learning path, or what is left of it, is the learning path capability's job."
        ),
        toolset=toolset,
        placements=frozenset({Placement.HOME.value, Placement.LEARNING_PATH.value, Placement.COURSE_PAGE.value}),
        action_types=frozenset({"study_plan.replace"}),
        model_tier=ModelTier.FAST,
        daily_quota=40,
        eval_suite="evals/capabilities/learner_progress_coach",
        completion_check=_looked_before_advising,
    )
)
