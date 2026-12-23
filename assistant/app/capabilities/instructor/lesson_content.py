"""Read one lesson of the course on screen as text: what the instructor means when they attach it with "@"."""

import re
from typing import Any

import anyio
import httpx
from pydantic_ai import RunContext

from app.agent.deps import AgentDeps
from app.capabilities.instructor.common import editor_curriculum, call_learning, course_on_screen
from app.materials.extract import UnsupportedMaterial, extract
from app.security.untrusted import untrusted

MAX_CHARS = 12_000
MAX_FILE_BYTES = 20 * 1024 * 1024
FETCH_TIMEOUT_SECONDS = 20
_VTT_NOISE = re.compile(r"^(WEBVTT.*|NOTE.*|\d+|[\d:.]+ --> .*)$")


def _base(course_id: str, lesson_id: str) -> str:
    return f"/api/v1/courses/{course_id}/lessons/{lesson_id}"


def _plain_vtt(vtt: str) -> str:
    """The spoken words of a WebVTT file, without cue numbers and timings."""
    return " ".join(line.strip() for line in vtt.splitlines() if line.strip() and not _VTT_NOISE.match(line.strip()))


def _cut(text: str) -> dict[str, Any]:
    return {"text": untrusted(text, "instructor_lesson", MAX_CHARS), "cut": len(text) > MAX_CHARS}


async def read_article(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    body = await call_learning(ctx, "GET", f"{_base(course_id, lesson_id)}/articles")
    if "error" in body or not body.get("articleUrl"):
        return body if "error" in body else {"note": "The article has no file yet."}
    try:
        async with httpx.AsyncClient(timeout=FETCH_TIMEOUT_SECONDS, follow_redirects=True) as client:
            response = await client.get(body["articleUrl"])
        response.raise_for_status()
        if len(response.content) > MAX_FILE_BYTES:
            return {"error": "The article file is too large to read."}
        units = await anyio.to_thread.run_sync(extract, response.content, body.get("fileType") or "", body.get("fileName") or "")
    except UnsupportedMaterial as exc:
        return {"error": str(exc)}
    except httpx.HTTPError:
        return {"error": "The article file could not be fetched right now."}
    return {"file": body.get("fileName"), **_cut("\n".join(f"[{u.locator}] {u.text}" for u in units))}


async def _quiz(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    body = await call_learning(ctx, "GET", f"{_base(course_id, lesson_id)}/quizzes/questions")
    if isinstance(body, dict) and "error" in body:
        return body
    return {"questions": [
        {"question": untrusted(q.get("questionText"), "instructor_lesson"), "options": [
            {"text": untrusted(o.get("optionText"), "instructor_lesson"), "correct": o.get("isCorrect")} for o in q.get("options") or []],
         "referenceAnswer": untrusted(q.get("referenceAnswer"), "instructor_lesson"), "explanation": untrusted(q.get("explanation"), "instructor_lesson")}
        for q in body or []]}


async def _video(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    base = f"{_base(course_id, lesson_id)}/videos"
    out: dict[str, Any] = {}
    tracks = await call_learning(ctx, "GET", f"{base}/subtitles")
    if isinstance(tracks, list) and tracks:
        track = next((t for t in tracks if t.get("isDefault")), tracks[0])
        content = await call_learning(ctx, "GET", f"{base}/subtitles/{track.get('id')}/content")
        if isinstance(content, dict) and content.get("content"):
            out["transcript"] = _cut(_plain_vtt(content["content"]))
            out["transcriptLanguage"] = track.get("languageCode")
    questions = await call_learning(ctx, "GET", f"{base}/questions")
    if isinstance(questions, list):
        out["inVideoQuestions"] = [
            {"atSeconds": q.get("timestampSeconds"), "question": untrusted(q.get("questionText"), "instructor_lesson"),
             "options": [{"text": untrusted(o.get("optionText"), "instructor_lesson"), "correct": o.get("isCorrect")} for o in q.get("options") or []]}
            for q in questions]
    return out or {"note": "The video has no subtitles or in-video questions yet."}


async def _assignment(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    body = await call_learning(ctx, "GET", f"{_base(course_id, lesson_id)}/assignments")
    if "error" in body:
        return body
    return {"description": untrusted(body.get("description"), "instructor_lesson", MAX_CHARS)}


async def _lab(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    body = await call_learning(ctx, "GET", f"{_base(course_id, lesson_id)}/lab")
    if "error" in body:
        return body
    draft = body.get("draft") or {}
    # the author's own lab: an address in it is part of the exercise, and the kind decides how it is rewritten
    return {"statement": untrusted(draft.get("statement"), "instructor_lesson", MAX_CHARS, mask=False),
            "kind": draft.get("kind", "CODE") if draft else None, "runtimeId": draft.get("referenceRuntimeId"),
            "stackId": draft.get("stackId"), "imageId": draft.get("imageId")}


_READERS = {"ARTICLE": read_article, "QUIZ": _quiz, "VIDEO": _video, "ASSIGNMENT": _assignment, "LAB": _lab}


async def learning_read_lesson(ctx: RunContext[AgentDeps], lesson_id: str) -> dict[str, Any]:
    """Read one lesson of the course on screen as text. An article gives the text of its file, a quiz its questions and
    answers, a video its transcript and in-video questions, an assignment its brief, a lab its statement. Use it when the
    instructor attaches or names a lesson; the lesson ids are in learning_get_draft_curriculum and the attachments.

    Args:
        lesson_id: The lesson's id.
    """
    course_id = course_on_screen(ctx)
    curriculum = await editor_curriculum(ctx, course_id)
    if "error" in curriculum:
        return curriculum
    lesson = next((l for s in curriculum.get("sections") or [] for l in s.get("lessons") or [] if l.get("id") == lesson_id), None)
    if lesson is None:
        return {"error": "No lesson with that id in this course's draft."}
    reader = _READERS.get(lesson.get("lessonType"))
    if reader is None:
        return {"error": f"Lessons of type {lesson.get('lessonType')} cannot be read."}
    return {"lessonId": lesson_id, "title": lesson.get("title"), "lessonType": lesson.get("lessonType"), **await reader(ctx, course_id, lesson_id)}
