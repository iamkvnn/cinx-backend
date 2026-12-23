"""Draft an answer to a learner's question for the instructor to edit and post themselves; nothing is posted here."""

from typing import Any

from pydantic_ai import FunctionToolset, ModelRetry, RunContext

from app.agent import citations
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.agent.turns import called
from app.capabilities.instructor.common import TRANSCRIPT_SOURCE, call_learning, materials_search
from app.knowledge.embedder import EmbeddingError
from app.knowledge.transcripts import lesson_of
from app.security.untrusted import untrusted


async def qna_get_question(ctx: RunContext[AgentDeps], question_id: str) -> dict[str, Any]:
    """The learner's question: title, text, course and lesson. The asker's identity is left out on purpose.

    Args:
        question_id: The id of the question the instructor is answering.
    """
    body = await call_learning(ctx, "GET", f"/api/v1/community/qna/questions/{question_id}")
    if "error" in body:
        return body
    return {"questionId": body.get("id"), "courseId": body.get("courseId"), "lessonId": body.get("lessonId"),
            "title": untrusted(body.get("title"), "learner_question"),
            "content": untrusted(body.get("content"), "learner_question"), "answers": body.get("answersCount")}


async def lesson_transcript_search(ctx: RunContext[AgentDeps], query: str) -> dict[str, Any]:
    """Search what the course's published videos say, to ground the answer. Excerpts open with [mm:ss].

    Args:
        query: What the question is about.
    """
    course_id = ctx.deps.context.courseId
    if not course_id:
        raise ModelRetry("Read the question with qna_get_question first; its course is the one to search.")
    if ctx.deps.search_knowledge is None:
        return {"available": False}
    try:
        passages = await ctx.deps.search_knowledge(query, TRANSCRIPT_SOURCE, 5, course_id)
    except EmbeddingError:
        return {"error": "Transcript search is unavailable right now."}
    if not passages:
        return {"found": False, "note": "The course videos do not cover this. Do not cite them or invent "
                                        "what they say."}
    return {"found": True, "results": [{"lessonId": lesson_of(p.document_id), "lessonTitle": p.title,
                                        "excerpt": p.content, "matchedBy": p.matched_by} for p in passages]}


async def qna_not_covered(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """Call this when neither the videos nor the materials cover the question. Your reply is then shown to the instructor
    as a note and is not put in the reply box."""
    return {"next": "Tell the instructor in one short line that the course does not cover this question."}


def _read_question_first(turn, deps) -> str | None:
    if called(turn, {"qna_get_question"}):
        return None
    return "Read the learner's question with qna_get_question (the page reports its questionId) before drafting."


toolset = FunctionToolset([qna_get_question, lesson_transcript_search, materials_search, qna_not_covered], id="instructor.qna_assist")

qna_assist = registry.register(
    Capability(
        id="instructor.qna_assist",
        persona=Persona.INSTRUCTOR,
        title="Draft an answer to a learner's question",
        description="Write a short answer grounded in the course's videos and the instructor's materials, for the "
                    "instructor to edit and post.",
        instructions=(
            "Your final message is the answer draft itself, written as the instructor to the learner, in the learner's "
            "language, warm and short. Ground it in lesson_transcript_search and materials_search results and cite "
            "them inline as (Bài <lesson title>, [mm:ss]) or (<file>, <page>). If neither covers the question, call "
            "qna_not_covered, then say so in one line to the instructor, and do not invent an answer. Do not add a "
            "greeting to the instructor or comments around the draft: it goes straight into their reply box."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_QNA.value}),
        completion_check=_read_question_first,
        answer_check=citations.checker(citations.TIME, citations.PAGE),
    )
)
