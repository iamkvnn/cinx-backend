"""What an agent turn says back: the model's answer checks and the SSE events its tool calls map to."""

import re
import uuid
from collections.abc import Sequence
from typing import Any

from pydantic_ai import (
    FunctionToolCallEvent,
    FunctionToolResultEvent,
    ModelRetry,
    PartDeltaEvent,
    PartStartEvent,
    RunContext,
    TextPart,
    TextPartDelta,
)
from pydantic_ai.messages import ModelMessage, ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart, UserPromptPart

from app.agent import modes
from app.agent.cards import CARD_TOOLS, CONTROL_TOOLS, WAITING_CARDS
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Correction
from app.agent.turns import called, returned, sent_back, this_turn
from app.core.metrics import MODEL_RETRIES, TOOL_CALLS


def _again(ctx: RunContext[AgentDeps], reason: str, message: str) -> ModelRetry:
    selected = ctx.deps.selected
    MODEL_RETRIES.labels(selected.id if selected else "none", reason).inc()
    return ModelRetry(message)


def validate_output(ctx: RunContext[AgentDeps], output: str) -> str:
    if ctx.deps.waiting:
        # the card is the turn's result; the text is only the note that stands in for the skipped model call
        return output
    if not output.strip():
        raise _again(ctx, "empty", "Reply to the user in text.")
    capability = ctx.deps.selected
    turn = this_turn(ctx.messages)
    if not capability or not (ctx.deps.preloaded or ctx.deps.routed or called(turn, {"select_capability"})):
        # A small model answers a learner's question about the lesson from memory, without loading the tutor: on a
        # lesson page that answer gets one second look before it is taken.
        if _skipped_the_tutor(ctx.deps, turn):
            ctx.deps.nudged = True
            raise _again(
                ctx, "skipped_tutor",
                "The learner is watching a lesson. If their message is about this lesson, what it says, an exercise "
                f"in it, or where the course covers something: do not answer from memory. Call select_capability with "
                f"{modes.TUTOR_CAPABILITY} and read the lesson with its tools first. If it is about a quiz result or a "
                "platform policy, load that capability instead. Only when it is small talk or unrelated to the "
                "course, send the same reply again."
            )
        return output
    engaged = called(turn, {*capability.toolset.tools, *CARD_TOOLS})
    if (ctx.deps.preloaded or ctx.deps.routed) and not engaged:
        # A tutor mode is the learner's own choice of this job, so there is no fair refusal: the lesson is read first,
        # once in the conversation (a check round's later turns reuse what the first one read).
        unread = capability.completion_check(ctx.messages, ctx.deps) if ctx.deps.mode and capability.completion_check else None
        if unread:
            if ctx.retry < ctx.max_retries:
                raise _again(ctx, "unread", unread)
            # the model would not read it: the learner still gets its answer rather than an error
            return _held_to_mode(ctx, output)
        # Not chosen by the model, so no tool use may be a fair refusal: ask once, then take the answer.
        if _asks_user(output) or ctx.deps.nudged:
            return _held_to_mode(ctx, output)
        ctx.deps.nudged = True
        raise _again(
            ctx, "unused_tool",
            f"If this request is part of your job here ({capability.title}), call one of these tools now: "
            f"{', '.join(capability.toolset.tools)}. If it is not, send the same reply again."
        )
    # Smaller models announce a plan and stop; a turn that loaded tools must use them or ask the user.
    if not _asks_user(output) and not engaged:
        raise _again(
            ctx, "announced",
            f"You described what you will do but called none of the {capability.id} tools. "
            "Do it now by calling the tools, or ask the user the one question you need answered."
        )
    correction = capability.completion_check(turn, ctx.deps) if capability.completion_check else None
    reason = "completion" if correction else "answer_check"
    # the whole conversation: a follow-up ("make it shorter") may cite what an earlier turn's tools returned
    correction = correction or (capability.answer_check(output, ctx.messages) if capability.answer_check else None)
    if isinstance(correction, Correction):
        if ctx.retry >= ctx.max_retries:
            return correction.fallback
        correction = correction.message
    if correction:
        raise _again(ctx, reason, correction)
    return _held_to_mode(ctx, output)


def _skipped_the_tutor(deps: AgentDeps, turn: Sequence[ModelMessage]) -> bool:
    """A lesson page with the tutor on offer, and a reply given without any tool call or an earlier second look."""
    if deps.nudged or deps.placement is not Placement.LESSON_PLAYER or not deps.context.lessonId:
        return False
    if modes.TUTOR_CAPABILITY not in deps.available:
        return False
    return not any(part.part_kind == "tool-call" for message in turn for part in message.parts)


def _held_to_mode(ctx: RunContext[AgentDeps], output: str) -> str:
    """The length and question rules of the tutor mode the learner picked; after the last retry the answer stands."""
    selected = ctx.deps.selected
    if not ctx.deps.mode or not selected or selected.id != modes.TUTOR_CAPABILITY:
        return output
    correction = modes.check(output, ctx.deps.mode, ctx.deps.mode_step)
    if correction is None or ctx.retry >= ctx.max_retries:
        return output
    raise _again(ctx, "mode", correction.message)


_LIST_ITEM = re.compile(r"^\s*(?:\d+[.)]|[-*•])\s")


def _asks_user(output: str) -> bool:
    """The reply ends with a question, or with a question followed only by the options it offers."""
    lines = [line for line in output.splitlines() if line.strip()]
    while len(lines) > 1 and _LIST_ITEM.match(lines[-1]):
        lines.pop()
    return bool(lines) and lines[-1].rstrip().rstrip(")*_ ").endswith(("?", "？"))


def said_with_the_card(messages: Sequence[ModelMessage]) -> str:
    """What the model wrote in the reply that put the waiting card on screen: the turn's answer, often empty."""
    for message in reversed(messages):
        if message.kind == "response" and any(
                part.part_kind == "tool-call" and part.tool_name in WAITING_CARDS for part in message.parts):
            return "".join(part.content for part in message.parts if part.part_kind == "text").strip()
    return ""


def map_event(event: Any, deps: AgentDeps) -> list[dict[str, Any]]:
    if isinstance(event, PartStartEvent) and isinstance(event.part, TextPart) and event.part.content:
        return [sse_event("text_delta", {"delta": event.part.content})]
    if isinstance(event, PartDeltaEvent) and isinstance(event.delta, TextPartDelta) and event.delta.content_delta:
        return [sse_event("text_delta", {"delta": event.delta.content_delta})]
    if isinstance(event, FunctionToolCallEvent):
        part = event.part
        args = part.args_as_dict()
        if part.tool_name == "share_plan":
            return [sse_event("plan", {"steps": [str(step) for step in args.get("steps", [])][:5]})]
        if part.tool_name in CONTROL_TOOLS:
            return []
        return [sse_event("tool_start", {"callId": part.tool_call_id, "name": part.tool_name, "input": args})]
    if isinstance(event, FunctionToolResultEvent):
        return _tool_result(event, deps)
    return []


def _tool_result(event: FunctionToolResultEvent, deps: AgentDeps) -> list[dict[str, Any]]:
    part = event.part
    name = getattr(part, "tool_name", None) or "unknown"
    capability = deps.selected.id if deps.selected else "none"
    if name == "select_capability":
        if deps.selected and str(getattr(part, "content", "")).startswith("Loaded"):
            return [sse_event("capability_selected", {"capabilityId": deps.selected.id, "title": deps.selected.title})]
        return []
    if name in CONTROL_TOOLS:
        return _carried_events(part) if name in CARD_TOOLS else []
    failed = sent_back(part)
    content = getattr(part, "content", None)
    TOOL_CALLS.labels(capability, name, "error" if failed else "ok").inc()
    out = [sse_event("tool_result", {"callId": part.tool_call_id, "name": name, "ok": not failed})]
    if isinstance(content, dict) and content.get("status") == "PENDING_APPROVAL":
        out.append(sse_event("action_required", {"pendingAction": content.get("pendingAction")}))
    elif isinstance(content, dict) and content.get("status") == "GRADING_SUGGESTION":
        out.append(sse_event("grading_suggestion", content.get("suggestion") or {}))
    elif isinstance(content, dict) and content.get("status") == "LESSON_SUGGESTION":
        out.append(sse_event("lesson_suggestion", content.get("suggestion") or {}))
    elif isinstance(content, dict) and content.get("status") == "LINK":
        out.append(sse_event("link", content.get("link") or {}))
    # a tool that wrote a draft says what it changed; the page refreshes and marks it while the turn runs
    if isinstance(content, dict) and content.get("changed"):
        out.append(sse_event("changed", {"changes": content["changed"]}))
    return out + _carried_events(part)


def _carried_events(part: Any) -> list[dict[str, Any]]:
    """The events a tool attached to its result as metadata (ToolReturn), which the model never sees."""
    if not returned(part) or not isinstance(part.metadata, dict):
        return []
    return [sse_event(name, data) for name, data in part.metadata.get("events", [])]


def sse_event(name: str, data: dict[str, Any]) -> dict[str, Any]:
    return {"event": name, "data": data}


class CallLog:
    """The tool calls code made for the model: the page's events, and the messages the next turn reads."""

    def __init__(self, deps: AgentDeps):
        self.deps, self.calls, self.returns = deps, [], []

    def add(self, name: str, args: dict[str, Any], result: Any) -> list[dict[str, Any]]:
        call = ToolCallPart(tool_name=name, args=args, tool_call_id=f"lane-{uuid.uuid4().hex[:12]}")
        events = map_event(FunctionToolCallEvent(call), self.deps)
        returned = ToolReturnPart(tool_name=name, content=result, tool_call_id=call.tool_call_id)
        self.calls.append(call)
        self.returns.append(returned)
        return events + map_event(FunctionToolResultEvent(returned), self.deps)

    def messages(self, message: str) -> list[ModelMessage]:
        return [ModelRequest(parts=[UserPromptPart(content=message)]), ModelResponse(parts=self.calls),
                ModelRequest(parts=self.returns)]
