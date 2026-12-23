"""The agent loop: one Pydantic AI agent whose instructions and tools follow the persona and capability.

The model plans and calls tools on its own; code decides which capabilities and
tools exist for this caller, how many steps a turn may take, and what a write does.
"""

import copy
import re
import uuid
from collections.abc import AsyncIterator, Iterable, Sequence
from dataclasses import dataclass, replace
from typing import Annotated, Any, Literal

from pydantic import Field
from pydantic_ai import (
    Agent,
    AgentRunResultEvent,
    FunctionToolCallEvent,
    FunctionToolResultEvent,
    ModelRetry,
    PartStartEvent,
    RunContext,
    RunUsage,
    ToolReturn,
    UsageLimits,
)
from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart
from pydantic_ai.models import Model
from pydantic_ai.settings import ModelSettings
from pydantic_ai.tools import ToolDefinition

from app.agent import links, prompts
from app.agent.answers import LINK_CARDS, editing_lesson, map_event, said_with_the_card, sse_event, unconfirmed_edit, validate_output
from app.agent.cards import (  # noqa: F401  re-exported: callers and tests import these from here
    CARD_RETRIES,
    CARD_TOOLS,
    CONTROL_TOOLS,
    WAITING_CARDS,
    OutlineItem,
    QuestionOption,
    QuestionStep,
    TodoItem,
    card_return,
    questions_asked,
)
from app.agent.deps import AgentDeps
from app.agent.persona import CARD_PLACEMENTS, MAX_QUESTIONS
from app.agent.registry import Capability, Persona
from app.agent.tool_errors import ReadableToolErrors
from app.agent.waiting import EndAtWaitingCard, StopAtStepLimit, StopRepeating
from app.core.config import settings
from app.lesson_drafts.schemas import MAX_SCENES
from app.llm.gateway import model_settings

agent: Agent[AgentDeps, str] = Agent(deps_type=AgentDeps, output_type=str, retries=2, name="cinx-assistant",
                                     capabilities=[ReadableToolErrors(), EndAtWaitingCard(), StopRepeating(), StopAtStepLimit()])


@agent.instructions
def _instructions(ctx: RunContext[AgentDeps]) -> str:
    return prompts.instructions(ctx.deps)


async def _prepare_select(ctx: RunContext[AgentDeps], tool: ToolDefinition) -> ToolDefinition | None:
    """Hidden when the page's only capability is preloaded; otherwise its id is one of the listed ones, as an enum."""
    if ctx.deps.preloaded or not ctx.deps.available:
        return None
    schema = copy.deepcopy(tool.parameters_json_schema)
    schema["properties"]["capability_id"]["enum"] = list(ctx.deps.available)
    return replace(tool, parameters_json_schema=schema)


@agent.tool(prepare=_prepare_select)
async def select_capability(ctx: RunContext[AgentDeps], capability_id: str) -> str:
    """Load the tools of one capability from the list in your instructions.

    Args:
        capability_id: The id exactly as listed, for example learner.course_search.
    """
    capability = ctx.deps.available.get(capability_id)
    if capability is None:
        raise ModelRetry(f"Unknown capability {capability_id!r}. Choose one of: {', '.join(ctx.deps.available)}")
    ctx.deps.selected = capability
    return loaded_note(capability)


def loaded_note(capability: Capability) -> str:
    # small models call the capability id itself as a tool; naming the real tools stops that
    return (f"Loaded {capability.id}. Call its tools now: {', '.join(capability.toolset.tools)}. "
            f"{capability.id} itself is not a tool.")


def preload_single(deps: AgentDeps) -> bool:
    """A page with one capability needs no choice: load it before the model's first step."""
    if deps.selected is not None or len(deps.available) != 1:
        return False
    deps.selected, deps.preloaded = next(iter(deps.available.values())), True
    return True


async def _prepare_plan(ctx: RunContext[AgentDeps], tool: ToolDefinition) -> ToolDefinition | None:
    # a plan costs a model round trip: only a capability whose job takes many steps (raised caps) offers one
    selected = ctx.deps.selected
    return tool if selected is not None and selected.max_model_requests else None


@agent.tool_plain(prepare=_prepare_plan)
def share_plan(steps: list[str]) -> str:
    """Show the user the steps you are about to take, before taking them.

    Args:
        steps: Two to five short steps, in the user's language.
    """
    return "Plan shown to the user."


async def _prepare_link(ctx: RunContext[AgentDeps], tool: ToolDefinition) -> ToolDefinition | None:
    # deep links open learner pages; the Studio and admin copilots have none yet
    return tool if ctx.deps.persona is Persona.LEARNER else None


# the text written before a link call is often only "let me open it", so the answer is asked for after the card
LINK_NOTE = ("The card is on screen below your answer. Text you wrote before this call is still shown: if it already "
             "answers, add one short line at most. Otherwise write the complete answer now: answer every part of the question "
             "directly, with the names, numbers or timestamps you found, and correct a wrong assumption in it. If the "
             "lesson a search found holds the answer, use what it says. Do not announce the card, paste a URL or call "
             "share_link again.")


@agent.tool(prepare=_prepare_link)
async def share_link(
    ctx: RunContext[AgentDeps],
    kind: str,
    path_id: str | None = None,
    course_id: str | None = None,
    lesson_id: str | None = None,
    seconds: int | None = None,
) -> dict[str, Any]:
    """Offer a card that opens another page: the learner's path, this conversation's path draft, or a lesson at a moment.

    You never move the page yourself; use this when your answer points somewhere else.

    Args:
        kind: path, workspace or lesson.
        path_id: For path: a pathId from learning_get_my_paths.
        course_id: For lesson: the course id.
        lesson_id: For lesson: a lessonId from learning_get_course_curriculum.
        seconds: For lesson, optional: the moment in its video to start at.
    """
    if len(ctx.deps.shared_links) >= links.MAX_PER_TURN:
        return "Enough links in this answer. Do not call share_link again; answer the learner in text now."
    try:
        link = await links.resolve(ctx.deps, kind, path_id, course_id, lesson_id, seconds)
    except links.LinkError as exc:
        raise ModelRetry(f"No link: {exc}") from exc
    # small models repeat a call that worked; the card is already on screen, so the turn moves on
    if link in ctx.deps.shared_links:
        return "That card is already shown. Do not call share_link again for it; answer the learner in text now."
    ctx.deps.shared_links.append(link)
    return {"status": "LINK", "link": link, "note": LINK_NOTE}


@agent.tool
async def remember(ctx: RunContext[AgentDeps], kind: str, text: str) -> dict[str, Any] | str:
    """Ask the learner to let you remember something lasting about them, for later conversations.

    Use it only for a goal, a study preference or relevant background the learner told you, never for
    contact, payment or health details. Nothing is saved until they approve it.

    Args:
        kind: GOAL, PREFERENCE or BACKGROUND.
        text: One short sentence in the learner's language, e.g. "Become a Java backend developer in 6 months".
    """
    if not ctx.deps.memory_enabled or ctx.deps.propose_memory is None:
        return "Memory is off for this learner: say so, and that they can turn it on under memory management in the chat history."
    try:
        return await ctx.deps.propose_memory(kind.upper(), text)
    except ValueError as exc:
        raise ModelRetry(f"Not saved: {exc}. Use GOAL, PREFERENCE or BACKGROUND and no contact or payment details.") from exc


async def _prepare_card(ctx: RunContext[AgentDeps], tool: ToolDefinition) -> ToolDefinition | None:
    # the cards belong to the instructor's lesson-authoring pages
    return tool if ctx.deps.placement in CARD_PLACEMENTS else None


@agent.tool(prepare=_prepare_card, retries=CARD_RETRIES)
async def ask_user(
    ctx: RunContext[AgentDeps],
    question: Annotated[str, Field(min_length=1)],
    options: Annotated[list[QuestionOption | str], Field(min_length=2, max_length=6)],
    step: QuestionStep | str | int | None = None,
) -> ToolReturn | str:
    """Ask the instructor one question with two to four answers to pick from, before writing or creating anything.

    Use it when the goal, audience, length or scope is open; never for what the page, the draft or the materials already
    say. One question per turn, at most three for one request. Then stop and wait for the answer.

    Args:
        question: One short question in the instructor's language.
        options: Two to four answers, each a short label and optionally a one-line hint; put your suggestion first.
        step: When you plan several questions, which one this is (n) of how many (total).
    """
    if questions_asked(ctx.messages) > MAX_QUESTIONS:
        return (f"You have asked {MAX_QUESTIONS} questions already. Do not call ask_user again: use what you know and "
                "show the scene list with propose_scene_outline, or say what is still unclear in text.")
    # a bare string is a label; more than four answers keep the first four
    picked = [QuestionOption(label=o) if isinstance(o, str) else o for o in options][:4]
    data: dict[str, Any] = {"id": uuid.uuid4().hex[:12], "question": question[:200],
                            "options": [option.model_dump(exclude_none=True) for option in picked]}
    # "1 of 2", "1/2" or a bare number are read like {n, total}; anything else shows no step
    if not isinstance(step, QuestionStep) and step is not None:
        numbers = [int(n) for n in re.findall(r"\d+", str(step))][:2]
        step = QuestionStep(n=numbers[0], total=numbers[-1]) if numbers and min(numbers) >= 1 else None
    if step is not None:
        data["step"] = {"n": min(step.n, MAX_QUESTIONS), "total": min(max(step.total, step.n), MAX_QUESTIONS)}
    ctx.deps.waiting = True
    return card_return("The question is on screen with its options. Your turn ends here; the answer comes as the next "
                 f"message. Question id: {data['id']}.", "question", data)


@agent.tool(prepare=_prepare_card, retries=CARD_RETRIES)
async def propose_scene_outline(
    ctx: RunContext[AgentDeps],
    title: Annotated[str, Field(min_length=1, max_length=160)],
    items: Annotated[list[OutlineItem], Field(min_length=2, max_length=MAX_SCENES)],
    materials_only: bool = False,
    lesson_language: Literal["vi", "en"] | None = None,
    lesson_id: str | None = None,
) -> ToolReturn:
    """Show the instructor the list of scenes you plan, to approve or change, before you write or restructure a draft.

    Args:
        title: The lesson's title.
        lesson_id: The lesson the scenes are for; leave empty for the lesson on screen.
        materials_only: True if the instructor requires the lesson to use only their materials.
        lesson_language: The requested content language, independent of chat. Use it for the scene titles too.
        items: The scenes in order: kind, a short title and the seconds. Kinds: title (the opening), bullets (points
            to read), code (anything shown as code: a query, a command, a snippet; an example of one is a code scene,
            not bullets), compare (two things side by side), takeaway (the closing).
    """
    if materials_only and not ctx.deps.material_refs:
        raise ModelRetry("Search the requested materials first. If unavailable ask for the missing source.")
    lesson_id = lesson_id or ctx.deps.context.lessonId
    if not lesson_id:
        raise ModelRetry("No lesson on screen: find it with learning_get_draft_curriculum and pass lesson_id.")
    data = {"id": uuid.uuid4().hex[:12], "title": title, "materialsOnly": materials_only,
            "items": [item.model_dump() for item in items], "lessonId": lesson_id}
    if lesson_language:
        data["lessonLanguage"] = lesson_language
    ctx.deps.waiting = True
    return card_return("The outline is on screen. Your turn ends here: do not write the draft until the instructor approves "
                 f"it or asks for changes. Outline id: {data['id']}.", "outline", data)


@agent.tool(prepare=_prepare_card, retries=CARD_RETRIES)
async def report_progress(
    ctx: RunContext[AgentDeps],
    title: Annotated[str, Field(min_length=1, max_length=120)],
    items: Annotated[list[TodoItem], Field(min_length=1, max_length=12)],
    percent: Annotated[int | None, Field(ge=0, le=100)] = None,
    id: Annotated[str, Field(pattern=r"^[A-Za-z0-9_-]{1,40}$")] = "progress",
) -> ToolReturn:
    """Show a checklist for work of several steps; call it again with the same id to update it as steps finish.

    List only what you do in this reply. The card does not change afterwards, so a step that waits for an approval or a
    later request never gets ticked: say what comes next in your answer instead. For the same reason a note never says
    that something waits for approval; a proposal you made is a finished step, and its own card shows whether it was approved.

    Args:
        title: What the work is, in the instructor's language.
        items: Each step with its state: todo, doing, done or failed, and an optional short note.
        percent: Optional overall progress, 0 to 100.
        id: Keep the same id to update one checklist; use another for a different one.
    """
    data: dict[str, Any] = {"id": id, "title": title, "items": [item.model_dump(exclude_none=True) for item in items]}
    if percent is not None:
        data["percent"] = percent
    return card_return("Progress shown.", "todo", data)


@agent.tool(prepare=_prepare_card, retries=CARD_RETRIES)
async def request_build(ctx: RunContext[AgentDeps], draft_id: str, voice: str | None = None) -> ToolReturn | str:
    """Ask the instructor to build the video of the lesson's ready draft. You never start a build: a card with a button
    appears and they press it (it spends their minutes).

    Args:
        draft_id: The draftId from lesson_draft_read.
        voice: Optional voice id the instructor chose; leave out to use the draft's.
    """
    course_id, lesson_id = ctx.deps.context.courseId, ctx.deps.context.lessonId
    if ctx.deps.lesson_drafts is None or not course_id or not lesson_id:
        return "No lesson is open, so there is nothing to build. Ask the instructor to open the lesson's AI draft."
    draft = await ctx.deps.lesson_drafts.read(course_id, lesson_id)
    if draft is None or draft["id"] != draft_id:
        raise ModelRetry("That draft is not the one of the lesson on screen: call lesson_draft_read for its draftId.")
    if draft["lessonType"] != "VIDEO":
        return "Only a VIDEO lesson becomes a video; an ARTICLE is exported as a reading PDF from the panel."
    if draft["status"] != "OPEN":
        return "The draft is not ready yet. Tell the instructor to ask again when its first draft is written."
    data = {"kind": "build_video", "draftId": draft["id"], "lessonId": lesson_id, "seconds": draft["seconds"],
            "voice": voice or draft.get("voice")}
    return card_return("The permission card is on screen. Write at most one short sentence: the video starts only when the "
                 "instructor presses its button.", "permission", data)


@agent.toolset
def _capability_tools(ctx: RunContext[AgentDeps]):
    # Re-evaluated every step, so tools appear as soon as a capability is selected.
    return ctx.deps.selected.toolset if ctx.deps.selected else None


agent.output_validator(validate_output)


@dataclass
class TurnResult:
    answer: str
    new_messages: list[ModelMessage]
    capability_id: str | None
    input_tokens: int
    output_tokens: int
    # what the conversation holds after this turn, for the context meter; None when the model reported no usage
    context_tokens: int | None = None


def context_tokens(messages: Sequence[ModelMessage]) -> int | None:
    """The last model request's prompt plus its answer: what the next turn starts from."""
    for message in reversed(messages):
        if isinstance(message, ModelResponse) and (message.usage.input_tokens or message.usage.output_tokens):
            return (message.usage.input_tokens or 0) + (message.usage.output_tokens or 0)
    return None


def usage_limits(capabilities: Iterable[Capability] = ()) -> UsageLimits:
    """The defaults, raised to the largest cap among the capabilities this turn may load."""
    items = list(capabilities)
    requests = max([settings.AGENT_MAX_MODEL_REQUESTS, *(c.max_model_requests or 0 for c in items)])
    tools = max([settings.AGENT_MAX_TOOL_CALLS, *(c.max_tool_calls or 0 for c in items)])
    return UsageLimits(request_limit=requests, tool_calls_limit=tools)


def turn_deadline(capabilities: Iterable[Capability] = ()) -> float:
    return max([settings.AGENT_TURN_DEADLINE_SECONDS, *(c.deadline_seconds or 0 for c in capabilities)])


async def stream_turn(
    message: str | None,
    deps: AgentDeps,
    history: Sequence[ModelMessage],
    model: Model,
    usage: RunUsage,
    settings: ModelSettings | None = None,
) -> AsyncIterator[dict[str, Any] | TurnResult]:
    """Yield SSE-shaped events, then the TurnResult last. ``usage`` is filled even if the run fails."""
    # loaded before the first step (the page's only capability, or the tutor a mode pins): the client hears it now
    if preload_single(deps) or (deps.preloaded and deps.selected):
        yield sse_event("capability_selected", {"capabilityId": deps.selected.id, "title": deps.selected.title})
    async with agent.run_stream_events(
        message,
        deps=deps,
        message_history=list(history),
        model=model,
        model_settings=settings or model_settings(),
        usage_limits=usage_limits(deps.available.values()),
        usage=usage,
    ) as events:
        streamed_text = held_text = False
        # kept: answer text followed by nothing but a link card. written and called: those of the current response
        kept = written = ""
        called: set[str] = set()
        async for event in events:
            # A new model response replaces text already shown (narration before tools, or a rejected answer).
            if isinstance(event, PartStartEvent) and event.index == 0 and streamed_text and not deps.waiting:
                if called and called <= LINK_CARDS:
                    if written:
                        kept = "\n\n".join(filter(None, [kept, written.strip()]))
                        yield sse_event("text_delta", {"delta": "\n\n"})
                else:
                    streamed_text = False
                    yield sse_event("text_reset", {})
                    if kept:
                        streamed_text = True
                        yield sse_event("text_delta", {"delta": kept + "\n\n"})
            if isinstance(event, PartStartEvent) and event.index == 0:
                written, called = "", set()
            if isinstance(event, FunctionToolCallEvent):
                called.add(event.part.tool_name)
            if isinstance(event, AgentRunResultEvent):
                usage = event.result.usage
                new_messages = event.result.new_messages()
                answer = said_with_the_card(new_messages) if deps.waiting else event.result.output
                if deps.waiting and unconfirmed_edit(deps, answer, new_messages):
                    answer = ""  # A question or proposal is not a saved edit.
                if held_text and new_messages and not deps.waiting:
                    # Use the validated fallback, never a rejected citation, on the next turn.
                    if isinstance(new_messages[-1], ModelResponse):
                        new_messages = [*new_messages[:-1], ModelResponse(parts=[TextPart(content=answer)],
                                                                         usage=new_messages[-1].usage,
                                                                         finish_reason=new_messages[-1].finish_reason)]
                # the checked answer joins or drops the kept text; the screen is redrawn when it shows something else
                if kept and not held_text and not deps.waiting and answer != f"{kept}\n\n{written.strip()}":
                    yield sse_event("text_reset", {})
                    yield sse_event("text_delta", {"delta": answer})
                for course in links.recommended_courses(deps, answer):
                    yield sse_event("link", course)
                if held_text and answer:
                    yield sse_event("text_delta", {"delta": answer})
                yield TurnResult(
                    answer=answer,
                    new_messages=new_messages,
                    capability_id=deps.selected.id if deps.selected else None,
                    input_tokens=usage.input_tokens or 0,
                    output_tokens=usage.output_tokens or 0,
                    context_tokens=context_tokens(new_messages),
                )
                continue
            if deps.waiting and not isinstance(event, (FunctionToolCallEvent, FunctionToolResultEvent)):
                # what stands in for the skipped model call is not new text from the model: nothing of it is shown
                continue
            for mapped in map_event(event, deps):
                # an answer that code still has to check is not shown while it is written, so none of it is taken back
                if mapped["event"] == "text_delta" and (editing_lesson(deps) or
                                                        (deps.selected and deps.selected.answer_check)):
                    held_text = True
                    continue
                if mapped["event"] == "text_delta":
                    streamed_text = True
                    written += mapped["data"]["delta"]
                yield mapped
