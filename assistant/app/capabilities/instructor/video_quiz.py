"""Questions shown during a video: drafted from its subtitles, written only once the instructor approves them."""

from typing import Any, Literal

from pydantic import BaseModel, Field, model_validator
from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.security.untrusted import untrusted
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.instructor import subtitles as subtitle_tools
from app.capabilities.instructor.common import editor_curriculum, call_learning, course_on_screen
from app.knowledge import subtitles
from app.tools.http import LEARNING, ServiceClient

VIDEO_ADD_QUESTIONS = "video.add_questions"

MAX_QUESTIONS = 10
MIN_GAP_SECONDS = 10
# cues are merged into blocks about this long, so a question's time lands where an idea ends
BLOCK_SECONDS, MAX_BLOCK_SECONDS = 15, 40
MAX_TRANSCRIPT_CHARS = 14_000


class VideoOption(BaseModel):
    optionText: str = Field(min_length=1, max_length=2000)
    isCorrect: bool


class VideoQuestion(BaseModel):
    questionText: str = Field(min_length=1, max_length=2000)
    questionType: Literal["SINGLE_CHOICE", "MULTI_CHOICE"]
    timestampSeconds: int = Field(ge=1, description="When the video stops to ask: the end of the block that explains it.")
    options: list[VideoOption] = Field(min_length=2, max_length=4)

    @model_validator(mode="after")
    def _key(self):
        correct = sum(o.isCorrect for o in self.options)
        if correct == 0 or (self.questionType == "SINGLE_CHOICE" and correct != 1):
            raise ValueError("A single choice question has exactly one right answer, a multiple choice one at least one.")
        return self


def _spacing_problem(times: list[int], taken: list[int], duration: int) -> str | None:
    for i, at in enumerate(times):
        if at > duration:
            return f"{at}s is past the end of the video ({duration}s)."
        if any(abs(at - other) < MIN_GAP_SECONDS for other in taken + times[:i]):
            return f"Questions must be at least {MIN_GAP_SECONDS} seconds apart; {at}s is too close to another."
    return None


class VideoQuestions(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    lessonId: str = Field(min_length=1, max_length=64)
    lessonTitle: str = Field(default="", max_length=300)
    durationSeconds: int = Field(ge=1)
    takenSeconds: list[int] = Field(default_factory=list)
    questions: list[VideoQuestion] = Field(min_length=1, max_length=MAX_QUESTIONS)

    @model_validator(mode="after")
    def _times(self):
        # the instructor's edits come through here too
        problem = _spacing_problem([q.timestampSeconds for q in self.questions], self.takenSeconds, self.durationSeconds)
        if problem:
            raise ValueError(problem)
        return self


def _base(course_id: str, lesson_id: str) -> str:
    return f"/api/v1/courses/{course_id}/lessons/{lesson_id}/videos"


def _lesson(ctx: RunContext[AgentDeps], lesson_id: str | None) -> str:
    chosen = (lesson_id or ctx.deps.context.lessonId or "").strip()
    if not chosen:
        raise ModelRetry("No lesson named or open: ask which video the questions are for.")
    return chosen


async def _title(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> str | None:
    body = await editor_curriculum(ctx, course_id)
    for section in body.get("sections") or []:
        for lesson in section.get("lessons") or []:
            if lesson.get("id") == lesson_id and lesson.get("lessonType") == "VIDEO":
                return lesson.get("title") or ""
    return None


async def _video(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    """The video's title, length and existing questions, or why it cannot take questions."""
    title = await _title(ctx, course_id, lesson_id)
    if title is None:
        return {"error": "Not a video lesson of this course."}
    video = await call_learning(ctx, "GET", _base(course_id, lesson_id))
    if "error" in video or not video.get("duration"):
        return {"error": "This lesson has no uploaded video yet. Say so."}
    asked = await call_learning(ctx, "GET", f"{_base(course_id, lesson_id)}/questions")
    if isinstance(asked, dict) and "error" in asked:
        return asked
    return {"title": title, "duration": int(video["duration"]), "asked": asked or []}


def _blocks(cues: list[subtitles.Cue]) -> list[dict[str, Any]]:
    blocks, words, start = [], [], None
    for cue in cues:
        start = cue.start_ms if start is None else start
        words.append(cue.text)
        length = (cue.end_ms - start) / 1000
        if length >= MAX_BLOCK_SECONDS or (length >= BLOCK_SECONDS and cue.text.rstrip().endswith((".", "?", "!"))):
            blocks.append({"endSeconds": cue.end_ms // 1000, "text": " ".join(words)})
            words, start = [], None
    if words:
        blocks.append({"endSeconds": cues[-1].end_ms // 1000, "text": " ".join(words)})
    return blocks


async def video_quiz_read(ctx: RunContext[AgentDeps], lesson_id: str = "") -> dict[str, Any]:
    """What a video says, block by block with the second each block ends, and the questions it already asks.

    Args:
        lesson_id: The video lesson; leave empty for the lesson open in the editor.
    """
    course_id, lesson = course_on_screen(ctx), _lesson(ctx, lesson_id)
    video = await _video(ctx, course_id, lesson)
    if "error" in video:
        return video
    base = _base(course_id, lesson)
    tracks = await call_learning(ctx, "GET", f"{base}/subtitles")
    if isinstance(tracks, dict):
        return tracks
    ready = sorted((t for t in tracks or [] if t.get("status") == "READY"), key=lambda t: not t.get("isDefault"))
    head = {"lessonId": lesson, "title": video["title"], "durationSeconds": video["duration"],
            "existingQuestions": [{"atSeconds": q.get("timestampSeconds"),
                                   "question": untrusted(q.get("questionText"), "instructor_lesson")}
                                  for q in video["asked"]]}
    if not ready:
        return {**head, "subtitles": "waiting for the instructor's review" if tracks else "none",
                "note": "No questions without approved subtitles. Say so: the instructor approves them in the lesson's "
                        "subtitle panel, or asks you to create them, then asks for the questions again."}
    content = await call_learning(ctx, "GET", f"{base}/subtitles/{ready[0].get('id')}/content")
    if "error" in content:
        return content
    cues, cut = subtitles.window(subtitles.parse(content.get("content") or ""), None, 0, 0, MAX_TRANSCRIPT_CHARS)
    if not cues:
        return {**head, "note": "The subtitle file has no spoken words. Say so."}
    return {**head, "language": ready[0].get("languageCode"), "cut": cut,
            "transcript": [{"endSeconds": b["endSeconds"], "text": untrusted(b["text"], "instructor_lesson")}
                           for b in _blocks(cues)]}


async def video_quiz_propose(ctx: RunContext[AgentDeps], questions: list[VideoQuestion], lesson_id: str = "") -> dict[str, Any]:
    """Propose questions for one video. Nothing is added until the instructor approves the card.

    Args:
        questions: One to ten questions, each answerable from what was said before its time.
        lesson_id: The video lesson; leave empty for the lesson open in the editor.
    """
    course_id, lesson = course_on_screen(ctx), _lesson(ctx, lesson_id)
    if not 1 <= len(questions) <= MAX_QUESTIONS:
        raise ModelRetry(f"Give one to {MAX_QUESTIONS} questions.")
    video = await _video(ctx, course_id, lesson)
    if "error" in video:
        return video
    ordered = sorted(questions, key=lambda q: q.timestampSeconds)
    taken = [int(q.get("timestampSeconds") or 0) for q in video["asked"]]
    problem = _spacing_problem([q.timestampSeconds for q in ordered], taken, video["duration"])
    if problem:
        raise ModelRetry(problem)
    return await ctx.deps.propose(VIDEO_ADD_QUESTIONS, {
        "courseId": course_id, "lessonId": lesson, "lessonTitle": video["title"],
        "durationSeconds": video["duration"], "takenSeconds": taken,
        "questions": [q.model_dump() for q in ordered]})


async def _add(payload: VideoQuestions, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    path = f"{_base(payload.courseId, payload.lessonId)}/questions"
    existing = await client.request(LEARNING, "GET", path, token)
    # learning keeps no idempotency key for these: a rerun skips what the lesson already asks
    there = {(q.get("timestampSeconds"), q.get("questionText")) for q in existing or []}
    added = 0
    for i, question in enumerate(payload.questions):
        if (question.timestampSeconds, question.questionText) in there:
            continue
        await client.request(LEARNING, "POST", path, token, json=question.model_dump(mode="json"),
                             idempotency_key=f"{idempotency_key}:{i}")
        added += 1
    return {"courseId": payload.courseId, "lessonId": payload.lessonId, "added": added}


action_types.register(ActionType(
    id=VIDEO_ADD_QUESTIONS, target_service="learning", payload_model=VideoQuestions, approver_rule=ApproverRule.SELF,
    preview=lambda p: {"lessonTitle": p.lessonTitle, "durationSeconds": p.durationSeconds,
                       "questions": [q.model_dump() for q in p.questions]},
    execute=_add, supersede_group="video_questions",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated")],
))


toolset = FunctionToolset([video_quiz_read, video_quiz_propose, subtitle_tools.subtitles_status,
                           subtitle_tools.subtitles_propose_generate], id="instructor.video_quiz")

video_quiz = registry.register(
    Capability(
        id="instructor.video_quiz",
        persona=Persona.INSTRUCTOR,
        title="Questions during a video",
        description="Write questions that stop a video lesson to check understanding, from its subtitles, each at a "
                    "time in the video. Not for the questions of a quiz lesson: that is writing a quiz.",
        instructions=(
            "These are questions that pop up while a video lesson plays, one video per request. If the instructor has "
            "not said how many they want, ask how many (suggest a number for the video's length) and stop there. "
            "Then read the video with video_quiz_read. Without approved subtitles do not write questions: say so, and "
            "when the instructor wants them created use subtitles_status then subtitles_propose_generate, and ask them "
            "to come back once the subtitles are approved. "
            "Write only from the transcript, in its language: each question checks an idea explained just before it, "
            "timed at the endSeconds of the block that finishes explaining it. Do not repeat an existing question or "
            "idea. If the transcript was cut, say which part you did not read. Then call video_quiz_propose; the card "
            "is where the instructor edits and approves, so do not repeat the questions in your answer and never say "
            "they were added before that. Answer in the instructor's language."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({VIDEO_ADD_QUESTIONS, subtitle_tools.GENERATE}),
        risk=RiskTier.MEDIUM,
    )
)
