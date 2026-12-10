"""See the course's subtitles and propose AI subtitle jobs (AP-27). Jobs start only once the instructor approves the
card, and every AI track still waits for the instructor's review in the lesson editor before learners see it."""

import asyncio
import re
from typing import Any, Literal

from pydantic import BaseModel, Field
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.agent.turns import called
from app.capabilities.instructor.common import call_learning, course_on_screen
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


GENERATE = "subtitle.generate"
TRANSLATE = "subtitle.translate"
# two reads per video lesson, a few at a time: a long course is cut rather than flooding learning
MAX_STATUS_LESSONS = 60
READ_CONCURRENCY = 6
MAX_CARD_LESSONS = 30
MAX_TARGET_LANGUAGES = 5
RUNNING = frozenset({"QUEUED", "PROCESSING"})
LANGUAGE = re.compile(r"^[a-z]{2,3}(-[a-z0-9]{2,8})?$")


class SubtitleLesson(BaseModel):
    lessonId: str = Field(min_length=1, max_length=64)
    title: str = Field(default="", max_length=200)


class SubtitleGenerate(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    lessons: list[SubtitleLesson] = Field(min_length=1, max_length=MAX_CARD_LESSONS)
    # "auto" lets the speech model detect the spoken language
    languageCode: str = Field(default="auto", max_length=16)


class TranslateLesson(SubtitleLesson):
    targets: list[str] = Field(min_length=1, max_length=MAX_TARGET_LANGUAGES)


class SubtitleTranslate(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    lessons: list[TranslateLesson] = Field(min_length=1, max_length=MAX_CARD_LESSONS)


def _subtitles_path(course_id: str, lesson_id: str) -> str:
    return f"/api/v1/courses/{course_id}/lessons/{lesson_id}/videos/subtitles"


def _track(track: dict[str, Any]) -> dict[str, Any]:
    return {
        "subtitleId": track.get("id"),
        "language": track.get("languageCode"),
        "name": track.get("displayName"),
        "status": track.get("status"),
        "source": track.get("source"),
        "isDefault": bool(track.get("isDefault")),
        "warnings": (track.get("qualityReport") or {}).get("warnings") or [],
        "reviewed": track.get("reviewedAt") is not None,
    }


def _failures(jobs: list[dict[str, Any]], tracks: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """The newest job per language, when it failed and nothing replaced it since (jobs come newest first)."""
    seen: set[str] = set()
    failed = []
    for job in jobs:
        language = job.get("targetLanguageCode") or ""
        if language in seen:
            continue
        seen.add(language)
        replaced = bool(tracks) if job.get("jobType") == "GENERATE_DEFAULT" else any(t["language"] == language for t in tracks)
        if job.get("status") == "FAILED" and not replaced:
            failed.append({"language": language, "error": (job.get("errorMessage") or "")[:200]})
    return failed


async def _lesson_state(ctx: RunContext[AgentDeps], course_id: str, lesson: dict[str, Any], gate: asyncio.Semaphore) -> dict[str, Any]:
    base = _subtitles_path(course_id, lesson["lessonId"])
    async with gate:
        try:
            tracks, jobs = await asyncio.gather(
                ctx.deps.client.request(LEARNING, "GET", base, ctx.deps.user.token),
                ctx.deps.client.request(LEARNING, "GET", f"{base}/jobs", ctx.deps.user.token),
            )
        except ToolHttpError as exc:
            if exc.status == 404:
                # learning answers 404 for a video lesson whose file is not uploaded yet
                return {**lesson, "hasVideo": False}
            if exc.status == 403:
                return {**lesson, "error": "The instructor's role on this course does not allow reading its subtitles."}
            return {**lesson, "error": exc.for_model()}
    rows = [_track(t) for t in tracks or []]
    return {
        **lesson,
        "hasVideo": True,
        "tracks": rows,
        "running": [{"language": j.get("targetLanguageCode"), "kind": j.get("jobType"), "progress": j.get("progressPercent")}
                    for j in jobs or [] if j.get("status") in RUNNING],
        "failed": _failures(jobs or [], rows),
    }


async def _video_lessons(ctx: RunContext[AgentDeps], course_id: str) -> list[dict[str, Any]] | dict[str, Any]:
    body = await call_learning(ctx, "GET", f"/api/v1/courses/{course_id}/draft/curriculum")
    if "error" in body:
        return body
    return [{"lessonId": l.get("id"), "title": l.get("title") or ""}
            for s in body.get("sections") or [] for l in s.get("lessons") or [] if l.get("lessonType") == "VIDEO"]


async def _states(ctx: RunContext[AgentDeps], course_id: str, only: set[str] | None = None) -> tuple[dict[str, dict[str, Any]], int] | dict[str, Any]:
    """The subtitle state of the course's video lessons (or just `only`), keyed by lessonId, and how many exist."""
    lessons = await _video_lessons(ctx, course_id)
    if isinstance(lessons, dict):
        return lessons
    wanted = [l for l in lessons if only is None or l["lessonId"] in only][:MAX_STATUS_LESSONS]
    gate = asyncio.Semaphore(READ_CONCURRENCY)
    states = await asyncio.gather(*(_lesson_state(ctx, course_id, l, gate) for l in wanted))
    return {s["lessonId"]: s for s in states}, len(lessons)


async def subtitles_status(ctx: RunContext[AgentDeps], scope: Literal["course", "this_lesson"] = "course") -> dict[str, Any]:
    """The subtitles of the course's video lessons: tracks with their review status and quality warnings, jobs
    running, jobs that failed, and lessons with no subtitles yet. Read this before proposing anything.

    Args:
        scope: "course" for every video lesson, or "this_lesson" for the lesson open in the editor.
    """
    course_id = course_on_screen(ctx)
    on_screen = ctx.deps.context.lessonId
    if scope == "this_lesson" and not on_screen:
        raise ModelRetry("No lesson is open in the editor: read the whole course, or ask which lesson.")
    read = await _states(ctx, course_id, {on_screen} if scope == "this_lesson" else None)
    if isinstance(read, dict):
        return read
    states, total = read
    if scope == "this_lesson" and not states:
        return {"lessonOnScreen": on_screen, "error": "The lesson open in the editor is not a video lesson of this course."}
    lessons = list(states.values())
    tracks = [t for s in lessons for t in s.get("tracks") or []]
    return {
        "courseId": course_id,
        "lessonOnScreen": on_screen,
        "lessons": lessons,
        "totals": {
            "videoLessons": total,
            "withoutSubtitles": sum(1 for s in lessons if s.get("hasVideo") and not s.get("tracks") and not s.get("running")),
            "withoutVideo": sum(1 for s in lessons if s.get("hasVideo") is False),
            "awaitingReview": sum(1 for t in tracks if t["status"] == "REVIEW_REQUIRED"),
            "withWarnings": sum(1 for t in tracks if t["warnings"]),
            "runningJobs": sum(len(s.get("running") or []) for s in lessons),
        },
        "truncated": scope == "course" and total > MAX_STATUS_LESSONS,
    }


def _ids(lesson_ids: list[str]) -> list[str]:
    ids = list(dict.fromkeys(i for i in lesson_ids if i))
    if not ids:
        raise ModelRetry("Name at least one lessonId from subtitles_status.")
    return ids


async def subtitles_propose_generate(ctx: RunContext[AgentDeps], lesson_ids: list[str],
                                     language_code: str | None = None) -> dict[str, Any]:
    """Propose AI subtitles for video lessons that have none. Nothing starts until the instructor approves the card.

    Args:
        lesson_ids: Video lessonIds from subtitles_status, at most 30 per card.
        language_code: The spoken language as an ISO code (vi, en, ...); leave it out to let the speech model detect it.
    """
    course_id = course_on_screen(ctx)
    ids = _ids(lesson_ids)
    language = (language_code or "auto").strip().lower()
    if language != "auto" and not LANGUAGE.match(language):
        raise ModelRetry("language_code is an ISO code such as vi or en; leave it out to detect the language.")
    read = await _states(ctx, course_id, set(ids))
    if isinstance(read, dict):
        return read
    states, _ = read
    eligible, skipped = [], []
    for lesson_id in ids:
        state = states.get(lesson_id)
        reason = (
            "not a video lesson of this course" if state is None
            else state["error"] if "error" in state
            else "no video uploaded yet" if not state["hasVideo"]
            else "already has subtitles" if state["tracks"]
            else "a subtitle job is already running" if state["running"]
            else None
        )
        if reason:
            skipped.append({"lessonId": lesson_id, "title": (state or {}).get("title"), "reason": reason})
        else:
            eligible.append({"lessonId": lesson_id, "title": state["title"]})
    if not eligible:
        return {"proposed": False, "skipped": skipped, "note": "Nothing to propose: tell the instructor why for each lesson."}
    result = await ctx.deps.propose(GENERATE, {"courseId": course_id, "lessons": eligible[:MAX_CARD_LESSONS],
                                               "languageCode": language})
    return {**result, "skipped": skipped, "notInThisCard": [l["lessonId"] for l in eligible[MAX_CARD_LESSONS:]]}


async def subtitles_propose_translate(ctx: RunContext[AgentDeps], lesson_ids: list[str],
                                      target_language_codes: list[str]) -> dict[str, Any]:
    """Propose AI translations of the lessons' default subtitles. A default track must be approved (READY) first.
    Nothing starts until the instructor approves the card.

    Args:
        lesson_ids: Video lessonIds from subtitles_status, at most 30 per card.
        target_language_codes: One to five ISO codes to translate into (en, ja, ...).
    """
    course_id = course_on_screen(ctx)
    ids = _ids(lesson_ids)
    targets = list(dict.fromkeys(code.strip().lower() for code in target_language_codes if code and code.strip()))
    if not 1 <= len(targets) <= MAX_TARGET_LANGUAGES or not all(LANGUAGE.match(code) for code in targets):
        raise ModelRetry("Give one to five target languages as ISO codes such as en or ja.")
    read = await _states(ctx, course_id, set(ids))
    if isinstance(read, dict):
        return read
    states, _ = read
    eligible, skipped = [], []
    for lesson_id in ids:
        state = states.get(lesson_id)
        if state is None or "error" in state or not state.get("hasVideo"):
            reason = "not a video lesson of this course" if state is None else state.get("error") or "no video uploaded yet"
            skipped.append({"lessonId": lesson_id, "title": (state or {}).get("title"), "reason": reason})
            continue
        source = next((t for t in state["tracks"] if t["isDefault"]), None)
        if source is None:
            skipped.append({"lessonId": lesson_id, "title": state["title"], "reason": "no subtitles to translate from yet"})
            continue
        if source["status"] != "READY":
            skipped.append({"lessonId": lesson_id, "title": state["title"],
                            "reason": "its default subtitles wait for the instructor's review; approve them first"})
            continue
        taken = {t["language"] for t in state["tracks"]} | {r["language"] for r in state["running"]}
        missing = [code for code in targets if code not in taken]
        if not missing:
            skipped.append({"lessonId": lesson_id, "title": state["title"], "reason": "already has these languages"})
            continue
        eligible.append({"lessonId": lesson_id, "title": state["title"], "targets": missing})
    if not eligible:
        return {"proposed": False, "skipped": skipped, "note": "Nothing to propose: tell the instructor why for each lesson."}
    result = await ctx.deps.propose(TRANSLATE, {"courseId": course_id, "lessons": eligible[:MAX_CARD_LESSONS]})
    return {**result, "skipped": skipped, "notInThisCard": [l["lessonId"] for l in eligible[MAX_CARD_LESSONS:]]}


async def _start(client: ServiceClient, token: str, course_id: str, lesson: SubtitleLesson, path: str,
                 body: dict[str, Any], key: str) -> dict[str, Any]:
    row = {"lessonId": lesson.lessonId, "title": lesson.title}
    try:
        made = await client.request(LEARNING, "POST", f"{_subtitles_path(course_id, lesson.lessonId)}{path}", token,
                                    json=body, idempotency_key=key)
    except ToolHttpError as exc:
        # learning refuses a second job for the same lesson and language: a rerun of this card skips what started
        if exc.status in (400, 409):
            return {**row, "result": "skipped", "reason": exc.detail[:200]}
        return {**row, "result": "failed", "reason": exc.for_model()[:200], "retryable": exc.retryable}
    jobs = made if isinstance(made, list) else [made]
    return {**row, "result": "started", "jobIds": [j.get("id") for j in jobs if isinstance(j, dict)]}


def _outcome(course_id: str, results: list[dict[str, Any]]) -> dict[str, Any]:
    started = sum(1 for r in results if r["result"] == "started")
    failed = [r for r in results if r["result"] == "failed"]
    if failed and not started:
        # nothing started: fail the run so a retry (or the instructor) can try again
        raise ToolHttpError(502, "SUBTITLE_JOBS_NOT_STARTED", failed[0]["reason"], any(r.get("retryable") for r in failed))
    return {"courseId": course_id, "started": started, "skipped": sum(1 for r in results if r["result"] == "skipped"),
            "failed": len(failed), "lessons": [{k: v for k, v in r.items() if k != "retryable"} for r in results]}


async def _generate(payload: SubtitleGenerate, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    body = {} if payload.languageCode == "auto" else {"languageCode": payload.languageCode}
    results = [await _start(client, token, payload.courseId, lesson, "/ai/default", body, f"{idempotency_key}:{i}")
               for i, lesson in enumerate(payload.lessons)]
    return _outcome(payload.courseId, results)


async def _translate(payload: SubtitleTranslate, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    results = [await _start(client, token, payload.courseId, lesson, "/ai/translations",
                            {"targetLanguageCodes": lesson.targets}, f"{idempotency_key}:{i}")
               for i, lesson in enumerate(payload.lessons)]
    return _outcome(payload.courseId, results)


action_types.register(ActionType(
    id=GENERATE, target_service="learning", payload_model=SubtitleGenerate, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"lessons": [l.title for l in p.lessons], "lessonCount": len(p.lessons), "language": p.languageCode},
    execute=_generate, supersede_group="subtitle_generate",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated")],
))
action_types.register(ActionType(
    id=TRANSLATE, target_service="learning", payload_model=SubtitleTranslate, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"lessons": [l.title for l in p.lessons], "lessonCount": len(p.lessons),
                       "languages": sorted({code for l in p.lessons for code in l.targets})},
    execute=_translate, supersede_group="subtitle_translate",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated")],
))


def _read_first(turn, deps) -> str | None:
    """A proposal follows a fresh read, so the answer describes the course as it is now."""
    if called(turn, {"subtitles_propose_generate", "subtitles_propose_translate"}) and not called(turn, {"subtitles_status"}):
        return "Read the course's subtitles with subtitles_status before proposing, and tell the instructor what you found."
    return None


toolset = FunctionToolset([subtitles_status, subtitles_propose_generate, subtitles_propose_translate],
                          id="instructor.subtitles")

subtitles = registry.register(
    Capability(
        id="instructor.subtitles",
        persona=Persona.INSTRUCTOR,
        title="Subtitles for the course's videos",
        description="See which video lessons lack subtitles or wait for review, and start AI subtitle or translation "
                    "jobs once the instructor approves.",
        instructions=(
            "Start with subtitles_status: scope course for the whole course, or this_lesson when the instructor means "
            "the lesson open in the editor. Report what you find in plain words: lessons without subtitles, tracks "
            "waiting for review and their warnings, jobs running or failed. "
            "To create subtitles, propose with subtitles_propose_generate; leave the language out unless the "
            "instructor names the spoken language. To translate, propose with subtitles_propose_translate; a lesson's "
            "default subtitles must be approved first. Tell the instructor about every lesson a proposal skipped and why. "
            "Nothing starts until the instructor approves the card in the panel: never say a job started before that. "
            "AI subtitles reach learners only after the instructor reviews and approves each track in the lesson's "
            "subtitle panel; you cannot approve them. Answer in the instructor's language."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({GENERATE, TRANSLATE}),
        risk=RiskTier.MEDIUM,
        completion_check=_read_first,
    )
)
