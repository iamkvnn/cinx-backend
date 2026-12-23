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

from app.agent import citations, evidence, language, modes
from app.agent.cards import CARD_TOOLS, CONTROL_TOOLS, WAITING_CARDS
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Correction
from app.agent.turns import called, returned, sent_back, this_turn
from app.core.metrics import MODEL_RETRIES, TOOL_CALLS


# cards that open a page: calling one brings the model nothing to rewrite its answer with
_LESSON_AUTHOR = "instructor.lesson_author"
LINK_CARDS = frozenset({"share_link", "coach_suggest_lesson"})


def _again(ctx: RunContext[AgentDeps], reason: str, message: str) -> ModelRetry:
    selected = ctx.deps.selected
    MODEL_RETRIES.labels(selected.id if selected else "none", reason).inc()
    return ModelRetry(message)


def evidence_check(capability_id, turn, question):
    results = [p for m in turn for p in m.parts if returned(p) and isinstance(p.content, dict)]
    if capability_id.endswith(".product_guide"):
        # only the learner's guide has the policy search
        if capability_id == "learner.product_guide" and evidence.asks_rule(question) and not any(
                p.tool_name == "search_guide_policy" and p.content.get("passages") for p in results):
            return Correction("Check eligibility separately with search_guide_policy.", language.POLICY_MISSING)
        guides = [p.content for p in results if p.tool_name == "search_product_guides"]
        if not guides or not any(g.get("passages") for g in guides):
            return Correction("Ask which screen the user means or search for the relevant guide.",
                              language.GUIDE_MISSING)
    if capability_id == "learner.policy_qa" and not any(
            p.tool_name == "knowledge_search_policy" and p.content.get("passages") for p in results):
        return Correction("Retrieve policy passages before stating a rule.", language.POLICY_MISSING)
    if capability_id == "learner.lab_tutor" and not any(
            p.tool_name == "learning_get_lab_context" and p.content.get("available") for p in results):
        return Correction("Read the current lab before answering.",
                          language.LAB_MISSING)
    return None


def _covers_lesson(reads: list, lesson: str | None, course_wide) -> bool:
    """Whether a transcript read of this turn holds the lesson on screen, or anything for a course-wide question."""
    for part in reads:
        data = part.content
        if not isinstance(data, dict):
            continue
        if (data.get("cues") or data.get("text")) and (not lesson or data.get("lessonId") == lesson or course_wide):
            return True
        if data.get("results") and (course_wide or any(hit.get("lessonId") == lesson for hit in data["results"])):
            return True
    return False


def _general_answer(ctx: RunContext[AgentDeps], output: str) -> str:
    """A general concept question: answered without speaking for the lesson, under a source disclaimer."""
    deps = ctx.deps
    if evidence.mentions_lesson(output) or any(citations.citations(output, frozenset({citations.TIME}))):
        if ctx.retry < ctx.max_retries:
            raise _again(ctx, "unsupported_lesson", "Explain only the general concept. Omit any mention of "
                         "the lesson and timestamps. A source disclaimer is added automatically.")
        return language.LESSON_MISSING.text(deps.reply_language)
    return language.GENERAL_NOTE.text(deps.reply_language) + "\n\n" + _held_to_mode(ctx, output)


def _tutor_answer(ctx: RunContext[AgentDeps], output: str, turn: list[ModelMessage]) -> str | None:
    """Handle missing sources before the generic tool checks. None continues normal validation."""
    deps = ctx.deps
    lesson = deps.context.lessonId
    reads = [p for m in turn for p in m.parts if returned(p) and p.tool_name in {
        "learning_get_lesson_transcript", "learning_search_course_transcripts"}]
    if _covers_lesson(reads, lesson, evidence.COURSE_WIDE.search(deps.question)):
        return None
    if evidence.general_question(deps.question):
        return _general_answer(ctx, output)
    if reads:
        # a quiz or a task is named for what it is, rather than reported as unreadable
        kind = next((p.content.get("lessonType") for p in reads
                     if isinstance(p.content, dict) and p.content.get("lessonId") == lesson), None)
        return language.LESSON_OF_KIND.get(kind, language.LESSON_MISSING).text(deps.reply_language)
    if deps.mode or evidence.mentions_lesson(deps.question):
        if ctx.retry >= ctx.max_retries:
            return language.LESSON_MISSING.text(deps.reply_language)
        raise _again(ctx, "unread", "Read the current lesson before describing it.")
    return None


_EDIT_CLAIM = re.compile(
    r"\b(?:đã\s+(?:được\s+)?(?:sửa|chỉnh|cập nhật|thay|viết lại|lưu|rút gọn|thêm|xoá|xóa|đổi|xong)"
    r"|(?:sửa|chỉnh|cập nhật|lưu|viết lại|rút gọn).{0,50}\bxong"
    r"|(?:i(?:'ve| have)?|we(?:'ve| have)?|has been|was)\s+(?:successfully\s+)?"
    r"(?:edited|updated|changed|rewritten|rewrote|saved|shortened|removed|added|fixed)"
    r"|(?:changes?|edits?) (?:saved|applied)|(?:^|[.!?]\s)(?:done|xong rồi))\b", re.I)
_EDIT_SUBJECT = re.compile(r"\b(?:cảnh|bản nháp|kịch bản|lời thoại|lời dẫn|scene[s]?|draft|narration|script)\b", re.I)


def editing_lesson(deps: AgentDeps) -> bool:
    return (deps.placement is Placement.INSTRUCTOR_LESSON_DRAFT or
            (deps.placement is Placement.INSTRUCTOR_COURSE and
             (bool(deps.context.lessonId) or deps.previous_capability_id == _LESSON_AUTHOR
              or (deps.selected is not None and deps.selected.id == _LESSON_AUTHOR)
              or bool(_EDIT_SUBJECT.search(deps.question)))))


# Scope past-tense markers to one statement. A recap must not excuse a second, new claim.
_EDIT_CLAUSES = re.compile(r"[.!?;\n]+|\b(?:nhưng|còn bây giờ|lượt này|bây giờ|but|now|this turn)\b", re.I)
_PAST_EDIT = re.compile(
    r"\b(?:(?:lượt(?: chat)?|lần|tin nhắn|phản hồi|phiên bản|bản|phiên|câu trả lời)(?: ngay)? (?:trước(?: đó)?|cũ|vừa rồi)"
    r"|trước đó|trước đây|từ trước|lúc trước|hôm qua"
    r"|(?:previous|prior|earlier|last|old) (?:turn|message|reply|version|revision|session)"
    r"|earlier|previously|yesterday)\b", re.I)


def _saved_edit(part: Any) -> bool:
    if not returned(part):
        return False
    content = part.content
    if isinstance(content, dict):
        if content.get("changed") is False or content.get("error") or content.get("available") is False:
            return False
        if part.tool_name == "lesson_draft_edit":
            return content.get("status") == "SAVED"
        if part.tool_name == "draw_scene_illustration":
            return content.get("changed") is True
    # Layout/style tools return prose to the model. The event, not its wording, confirms the write.
    # An artifact alone also accompanies a read or a job start.
    events = part.metadata.get("events", ()) if isinstance(part.metadata, dict) else ()
    return any(name in {"draft_change", "style_changed"} for name, _ in events)


def unconfirmed_edit(deps: AgentDeps, output: str, turn: Sequence[ModelMessage]) -> bool:
    if not editing_lesson(deps) or not (_EDIT_SUBJECT.search(output) or _EDIT_SUBJECT.search(deps.question)):
        return False
    if not any(_EDIT_CLAIM.search(clause.strip()) and not _PAST_EDIT.search(clause)
               for clause in _EDIT_CLAUSES.split(output)):
        return False
    return not any(_saved_edit(part) for message in turn for part in message.parts)


# a tool call the model wrote as text: the provider did not turn it into a call, and the user must not see it
_RAW_CALL = re.compile(r"<\s*/?\s*[|｜]|</?(?:tool_call|function_call|invoke)\b", re.I)


def raw_call(output: str) -> bool:
    return bool(_RAW_CALL.search(output))


def validate_output(ctx: RunContext[AgentDeps], output: str) -> str:
    if ctx.deps.waiting:
        # the card is the turn's result; the text is only the note that stands in for the skipped model call
        return output
    # "..." says nothing either; with an answer already written before a card there is nothing to ask again for
    if not any(c.isalnum() for c in output):
        output = said_before_a_link(this_turn(ctx.messages))
        if not output:
            raise _again(ctx, "empty", "Reply to the user in text.")
    if raw_call(output):
        raise _again(ctx, "raw_call", "Your reply held a tool call written as text. Call the tool properly, or answer in plain text.")
    capability = ctx.deps.selected
    turn = this_turn(ctx.messages)
    # joined before the checks, so what was said before the card is checked like the rest; a longer reply is a rewrite
    kept = said_before_a_link(turn)
    if kept and len(output) < len(kept):
        output = f"{kept}\n\n{output}"
    if unconfirmed_edit(ctx.deps, output, turn):
        if ctx.retry >= ctx.max_retries:
            return language.EDIT_UNCONFIRMED.text(ctx.deps.reply_language)
        raise _again(ctx, "unconfirmed_edit", "No draft or style change was confirmed this turn. If asked to edit, read the "
                     "current draft and apply the requested change. Otherwise describe its state without claiming an edit.")
    if capability and capability.id == modes.TUTOR_CAPABILITY:
        answer = _tutor_answer(ctx, output, turn)
        if answer is not None:
            return answer
    # switched off by the instructor: a fixed sentence, so no model wording can explain the lab anyway
    if any(returned(p) and p.tool_name == "learning_get_lab_context" and isinstance(p.content, dict)
           and p.content.get("turnedOff") for m in turn for p in m.parts):
        return language.LAB_OFF.text(ctx.deps.reply_language)
    if capability and capability.answer_check:
        correction = evidence_check(capability.id, turn, ctx.deps.question)
        if correction:
            if ctx.retry >= ctx.max_retries:
                return correction.resolve(ctx.deps.reply_language)
            raise _again(ctx, "missing_source", correction.message)
        correction = capability.answer_check(output, turn)
        if isinstance(correction, Correction):
            if ctx.retry >= ctx.max_retries:
                return correction.resolve(ctx.deps.reply_language)
            raise _again(ctx, "answer_check", correction.message)
        if correction:
            raise _again(ctx, "answer_check", correction)
    if not capability or not (ctx.deps.preloaded or ctx.deps.routed or called(turn, {"select_capability"})):
        return output
    engaged = called(turn, {*capability.toolset.tools, *CARD_TOOLS})
    if (not engaged and capability.id == _LESSON_AUTHOR and _PAST_EDIT.search(output)
            and _EDIT_CLAIM.search(output)):
        # Current claims were checked above. A recap needs no new write or unused-tool retry.
        return output
    if (ctx.deps.preloaded or ctx.deps.routed) and not engaged:
        # Not chosen by the model, so no tool use may be a fair refusal: ask once, then take the answer.
        if _asks_user(output) or ctx.deps.nudged or ctx.deps.resumed:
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
    if isinstance(correction, Correction):
        if ctx.retry >= ctx.max_retries:
            return correction.resolve(ctx.deps.reply_language)
        correction = correction.message
    if correction:
        raise _again(ctx, "completion", correction)
    return _held_to_mode(ctx, output)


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


def said_before_a_link(turn: Sequence[ModelMessage]) -> str:
    """Answer text written in the same reply as a card that brings nothing back: the reply after it replaces it."""
    said = []
    for message in turn:
        if message.kind != "response":
            continue
        called_tools = {p.tool_name for p in message.parts if p.part_kind == "tool-call"}
        if called_tools and called_tools <= LINK_CARDS:
            said.append("".join(p.content for p in message.parts if p.part_kind == "text").strip())
    return "\n\n".join(filter(None, said))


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
    content = getattr(part, "content", None)
    failed = sent_back(part) or (isinstance(content, dict) and
                                 (bool(content.get("error")) or content.get("available") is False
                                  or content.get("status") in ("FAILED", "UNAVAILABLE")))
    TOOL_CALLS.labels(capability, name, "error" if failed else "ok").inc()
    out = [sse_event("tool_result", {"callId": part.tool_call_id, "name": name, "ok": not failed, "version": 1,
                                    "status": "FAILED" if failed else "COMPLETED"})]
    if name == "learning_get_lesson_transcript" and isinstance(content, dict) and content.get("cues"):
        cues = content["cues"]
        out.append(sse_event("source_window", {"lessonId": content.get("lessonId"), "first": cues[0]["at"],
                                               "last": cues[-1]["at"], "truncated": bool(content.get("truncated"))}))
    if name == "materials_search" and isinstance(content, dict) and content.get("found"):
        # Only send source metadata to the client. Full excerpts stay in tool history.
        sources = []
        for hit in content.get("results", []):
            prefix, sep, _ = hit["excerpt"].partition("] ")
            locator = prefix[1:] if sep and prefix.startswith("[") and len(prefix) <= 24 else None
            if hit.get("segment") is not None:
                sources.append({"id": hit["materialId"], "file": hit["file"], "locator": locator,
                                "segment": hit["segment"] + 1, "total": hit.get("totalSegments")})
        if sources:
            out.append(sse_event("material_sources", {"sources": sources}))
    if isinstance(content, dict) and content.get("status") == "PENDING_APPROVAL":
        out.append(sse_event("action_required", {"pendingAction": content.get("pendingAction")}))
    elif isinstance(content, dict) and content.get("status") == "GRADING_SUGGESTION":
        out.append(sse_event("grading_suggestion", content.get("suggestion") or {}))
    elif isinstance(content, dict) and content.get("status") == "LESSON_SUGGESTION":
        out.append(sse_event("lesson_suggestion", content.get("suggestion") or {}))
    elif isinstance(content, dict) and content.get("status") == "LINK":
        out.append(sse_event("link", content.get("link") or {}))
    # a tool that wrote a draft says what it changed; the page refreshes and marks it while the turn runs
    # An illustration signals success with a boolean and refreshes via its artifact.
    if isinstance(content, dict) and isinstance(content.get("changed"), list) and content["changed"]:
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
