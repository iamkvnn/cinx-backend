from typing import Any

from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.agent import citations
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.agent.turns import called
from app.capabilities.instructor.lesson_content import read_article
from app.capabilities.learner.catalog_tools import learning_get_course_curriculum
from app.knowledge import subtitles
from app.knowledge.embedder import EmbeddingError
from app.knowledge.transcripts import lesson_of
from app.tools.http import LEARNING, ToolHttpError


BEFORE_MS = 120_000
AFTER_MS = 60_000
MAX_CHARS = 6_000
NO_ACCESS = {"NOT_ENROLLED_IN_COURSE", "LESSON_LOCKED", "FORBIDDEN"}
TRANSCRIPT_SOURCE = "TRANSCRIPT"
# more candidates than results: passages of lessons the learner cannot open are dropped
SEARCH_CANDIDATES = 10
SEARCH_RESULTS = 5


async def learning_get_lesson_transcript(
    ctx: RunContext[AgentDeps],
    course_id: str | None = None,
    lesson_id: str | None = None,
    around_seconds: int | None = None,
    language: str | None = None,
) -> dict[str, Any]:
    """What the lesson video says, with timestamps. Defaults to the lesson and moment the learner is watching.

    Args:
        course_id: Leave empty for the course on screen.
        lesson_id: Leave empty for the lesson on screen.
        around_seconds: Video second to centre on; leave empty for where the learner paused.
        language: Subtitle language code such as vi or en; leave empty for the default track.
    """
    page = ctx.deps.context
    on_screen = not course_id and not lesson_id
    course_id, lesson_id = course_id or page.courseId, lesson_id or page.lessonId
    if not course_id or not lesson_id:
        raise ModelRetry("No lesson on screen: ask which lesson, or pass course_id and lesson_id.")
    around_ms = around_seconds * 1000 if around_seconds is not None else page.positionMs
    base = f"/api/v1/courses/{course_id}/lessons/{lesson_id}/videos/subtitles"
    try:
        tracks = await ctx.deps.client.request(LEARNING, "GET", base, ctx.deps.user.token)
        track = _pick(tracks or [], language)
        if track is None:
            return {"lessonId": lesson_id, "available": False,
                    "note": "This lesson has no ready transcript. Say so; do not guess what the video says."}
        body = await ctx.deps.client.request(LEARNING, "GET", f"{base}/{track['id']}/content", ctx.deps.user.token)
    except ToolHttpError as exc:
        if exc.code in NO_ACCESS or exc.status == 403:
            return {"lessonId": lesson_id, "available": False, "reason": exc.code,
                    "note": "The learner cannot open this lesson yet. Tell them why; do not reveal its content."}
        # learning answers 404 for a lesson that is not a video; ids the model chose may simply be wrong
        if exc.status == 404 and on_screen:
            return await _without_video(ctx, course_id, lesson_id)
        if exc.retryable:
            return {"error": exc.for_model()}
        raise ModelRetry(exc.for_model()) from exc
    cues, truncated = subtitles.window(subtitles.parse(body.get("content") or ""), around_ms, BEFORE_MS, AFTER_MS,
                                       MAX_CHARS)
    return {
        "lessonId": lesson_id,
        "available": True,
        "language": track.get("languageCode"),
        # Machine transcripts mishear terms; the tutor should hedge on a word that looks wrong.
        "machineGenerated": str(track.get("source") or "").startswith("AI"),
        "aroundAt": subtitles.clock(around_ms) if around_ms is not None else None,
        "truncated": truncated,
        "cues": [{"at": subtitles.clock(cue.start_ms), "text": cue.text} for cue in cues],
    }


async def _without_video(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> dict[str, Any]:
    """A lesson with no subtitles to read: a reading is read from its file, any other kind is only named."""
    try:
        body = await ctx.deps.client.request(LEARNING, "GET", f"/api/v1/courses/{course_id}/curriculum", ctx.deps.user.token)
    except ToolHttpError:
        body = {}
    lesson = next((row for section in body.get("sections") or [] for row in section.get("lessons") or []
                   if row.get("id") == lesson_id), {})
    out = {"lessonId": lesson_id, "lessonType": lesson.get("lessonType"), "title": lesson.get("title")}
    if lesson.get("lessonType") == "ARTICLE":
        # learning answers this only to someone who may read the lesson
        read = await read_article(ctx, course_id, lesson_id)
        if read.get("text"):
            return {**out, **read, "available": True,
                    "note": "A reading, not a video: ground claims in its text and cite no video moments."}
    return {**out, "available": False,
            "note": "This lesson is not a video, so it has no transcript. Say so; do not guess what it says."}


async def learning_search_course_transcripts(ctx: RunContext[AgentDeps], query: str) -> dict[str, Any]:
    """Find where in this course's videos something is said, across all its lessons. Each excerpt carries
    [mm:ss] marks; cite the mark right before the sentence you use, with the lesson title. matchedBy "keyword" means the excerpt shares a word with the query but
    not its meaning: check that it really answers before citing it.

    Args:
        query: What to look for, in the learner's words (a concept, a term, a question).
    """
    course_id = ctx.deps.context.courseId
    if not course_id:
        raise ModelRetry("No course on screen: this search only works inside a course.")
    if ctx.deps.search_knowledge is None:
        return {"available": False, "note": "Transcript search is not available right now."}
    try:
        passages = await ctx.deps.search_knowledge(query, TRANSCRIPT_SOURCE, SEARCH_CANDIDATES, course_id)
    except EmbeddingError:
        return {"error": "Transcript search is unavailable right now. Use learning_get_lesson_transcript instead."}
    readable: dict[str, bool] = {}
    results = []
    for passage in passages:
        lesson_id = lesson_of(passage.document_id)
        if lesson_id is None:
            continue
        if lesson_id not in readable:
            readable[lesson_id] = await _can_read(ctx, course_id, lesson_id)
        if readable[lesson_id]:
            results.append({"lessonId": lesson_id, "lessonTitle": passage.title, "excerpt": passage.content,
                            "score": passage.score, "matchedBy": passage.matched_by})
        if len(results) >= SEARCH_RESULTS:
            break
    if not results:
        return {"found": False, "note": "Nothing in the lessons the learner can open matches. Say so; do not guess."}
    return {"found": True, "results": results}


async def _can_read(ctx: RunContext[AgentDeps], course_id: str, lesson_id: str) -> bool:
    """Learning's own rule (enrolled, prerequisites met, or a preview lesson), asked with the learner's token."""
    try:
        await ctx.deps.client.request(LEARNING, "GET", f"/api/v1/courses/{course_id}/lessons/{lesson_id}/videos/subtitles",
                                      ctx.deps.user.token)
        return True
    except ToolHttpError as exc:
        if exc.code in NO_ACCESS or exc.status in (403, 404):
            return False
        raise ModelRetry(exc.for_model()) from exc


def _pick(tracks: list[dict], language: str | None) -> dict | None:
    ready = [track for track in tracks if track.get("status") == "READY"]
    for wanted in (lambda t: language and t.get("languageCode") == language, lambda t: t.get("isDefault"),
                   lambda t: t.get("languageCode") == "vi", lambda t: True):
        for track in ready:
            if wanted(track):
                return track
    return None


def _read_lesson_first(turn, deps: AgentDeps) -> str | None:
    """On a lesson page the tutor grounds itself in the lesson before explaining it."""
    if not deps.context.lessonId or called(turn, {"learning_get_lesson_transcript", "learning_search_course_transcripts"}):
        return None
    return "Read the lesson with learning_get_lesson_transcript before answering about it."


toolset = FunctionToolset([learning_get_lesson_transcript, learning_search_course_transcripts, learning_get_course_curriculum],
                          id="learner.lesson_tutor")

lesson_tutor = registry.register(
    Capability(
        id="learner.lesson_tutor",
        persona=Persona.LEARNER,
        title="Tutor for this lesson",
        description="Explain, summarise or quiz the learner on the lesson they are watching, grounded in what it says.",
        instructions=(
            "Teach, do not just tell. Find out what the learner already thinks, then guide them with one question or "
            "hint at a time. Explain directly when they ask you to, or after two honest attempts. Never hand over the "
            "answer to a quiz or exercise of the course; help them reason towards it instead. Ground every claim about "
            "the lesson in the transcript and cite the moment as [mm:ss]. The transcript you read runs past the moment on "
            "screen (aroundAt): answer from what has already played, and when you use a later line say it comes later "
            "in the video. If the transcript is missing, say so and stay "
            "general; never invent what the video says. For a standalone concept question, give the general "
            "explanation directly without claiming it came from the lesson or citing times. A source note is "
            "added automatically when no transcript is available. When the learner asks where the course covers "
            "something beyond this lesson, use learning_search_course_transcripts and name the lesson with its moment. "
            "Asked where or when several things are taught, write every lesson and [mm:ss] in the text: one card "
            "cannot carry them all. "
            "Keep answers short and end with a question that checks understanding."
        ),
        toolset=toolset,
        placements=frozenset({Placement.LESSON_PLAYER.value}),
        risk=RiskTier.MEDIUM,
        eval_suite="evals/capabilities/learner_lesson_tutor",
        completion_check=_read_lesson_first,
        answer_check=citations.checker(citations.TIME),
    )
)
