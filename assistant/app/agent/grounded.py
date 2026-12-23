"""Lane A: one model call picks the capability, then code fetches what it surely needs, so the agent is called less.

- A policy question: search, then one call that writes the answer from the passages, held to the capability's check.
- A question about the lesson or the lab on screen: what is on screen is in the turn before the agent's first step.
- A new learning path, with lane B on: planned in two calls and written by code (agent/planned.py).
- Anything else routed: the agent starts with that capability loaded and may still switch.

Another conversation that stays in its capability keeps its tools; a message no capability fits runs the agent unchanged.
"""

import json
from collections.abc import AsyncIterator, Sequence
from dataclasses import replace
from typing import Any

from pydantic_ai import Agent, ModelRetry, RunContext, RunUsage
from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart
from pydantic_ai.models import Model
from pydantic_ai.settings import ModelSettings

from app.agent import evidence, language, modes, planned, prompts, router
from app.agent.answers import CallLog, raw_call, sse_event
from app.agent.deps import AgentDeps
from app.agent.persona import Persona
from app.agent.registry import Correction
from app.agent.runtime import TurnResult, context_tokens, stream_turn, usage_limits
from app.capabilities.learner.catalog_tools import learning_search_courses
from app.capabilities.learner.coach import learning_get_my_learning_overview, progress_coach
from app.capabilities.learner.course_search import course_search
from app.capabilities.learner.lab_tutor import lab_tutor, learning_get_lab_context
from app.capabilities.learner.learning_path import learning_path
from app.capabilities.learner.policy_qa import knowledge_search_policy, policy_qa
from app.capabilities.learner.quiz_review import (
    learning_get_my_quiz_attempts,
    learning_get_quiz_attempt_review,
    quiz_review,
)
from app.capabilities.learner.tutor import learning_get_lesson_transcript
from app.capabilities.product_guide import search_guide_policy, search_product_guides
from app.core.metrics import TURN_ROUTE_OVERRIDDEN
from app.llm.gateway import model_settings


async def _pick_lane(message, deps, history, model, usage, settings):
    if deps.persona is Persona.LEARNER:
        return await _lane(message, deps, history, model, usage, settings)
    return await _staff_lane(message, deps, history, model, usage, settings)


async def stream_lanes(message: str, deps: AgentDeps, history: Sequence[ModelMessage], model: Model, usage: RunUsage,
                       settings: ModelSettings | None = None) -> AsyncIterator[dict[str, Any] | TurnResult]:
    """stream_turn with a head start for the learner; same events, same result."""
    deps.question = message
    deps.reply_language = language.resolve(message, history, deps.context.uiLanguage)
    lane = await _pick_lane(message, deps, history, model, usage, settings)
    run = lane or stream_turn(message, deps, history, model, usage, settings)
    head_start = deps.selected.id if lane and deps.selected else None
    shown = None
    async for item in run:
        if isinstance(item, dict) and item["event"] == "capability_selected":
            if item["data"]["capabilityId"] == shown:
                continue
            shown = item["data"]["capabilityId"]
        if head_start and isinstance(item, TurnResult) and item.capability_id != head_start:
            TURN_ROUTE_OVERRIDDEN.labels(head_start, item.capability_id or "none").inc()
        yield item


async def _lane(message, deps, history, model, usage, settings):
    """The run that replaces the plain agent turn, or None."""
    if deps.mode:  # pinned to the tutor by the learner
        return (_prefetched(_transcript, message, message, deps, history, model, usage, settings)
                if deps.context.lessonId else None)
    route = await router.route(message, deps.available, deps.placement.value, deps.previous_capability_id, history,
                               model, usage, settings or model_settings(), usage_limits(deps.available.values()),
                               [f"{ref.kind} {ref.label!r}" for ref in deps.attachments])
    if route.capability_id is None:
        return None
    return await _lane_for(route, message, deps, history, model, usage, settings)


async def _lane_for(route, message, deps, history, model, usage, settings):
    """The lane of a routed message, once a capability was picked."""
    picked, question = route.capability_id, route.question or message
    if picked == policy_qa.id:
        _load(deps, picked)
        return _compose_policy(question, message, deps, history, model, usage, settings)
    new_path = picked == learning_path.id and route.new_path and await planned.no_open_draft(deps)
    # some sources are read again each turn; the others keep their tools and what the talk already read
    if history and picked == deps.previous_capability_id and not new_path and picked not in READ_EACH_TURN:
        return await _resume(picked, message, deps, history, model, usage, settings)
    elsewhere = picked == modes.TUTOR_CAPABILITY and (not deps.context.lessonId or evidence.COURSE_WIDE.search(message))
    fetch = None if elsewhere else FETCHERS.get(picked)
    if route.how == "single" and not (fetch or new_path):
        return None
    _load(deps, picked)
    # a head start, not a lock: select_capability stays, so the agent can correct a wrong route
    deps.preloaded, deps.routed = False, True
    if new_path:
        return _planned(message, deps, history, model, usage, settings)
    if fetch:
        return _prefetched(fetch, question, message, deps, history, model, usage, settings)
    return _routed(message, deps, history, model, usage, settings)


async def _staff_lane(message, deps, history, model, usage, settings):
    """The page's own work: what the talk was on, or the page's one job. How-to help is one question, picked by the agent."""
    work = [cid for cid in deps.available if not cid.endswith(".product_guide")]
    if deps.previous_capability_id in work:
        return await _resume(deps.previous_capability_id, message, deps, history, model, usage, settings)
    if len(work) != 1 or len(deps.available) == 1:
        return None
    _load(deps, work[0])
    deps.preloaded, deps.routed = False, True
    return _routed(message, deps, history, model, usage, settings)


async def _resume(capability_id, message, deps, history, model, usage, settings):
    """Restore the last turn's tools, keeping the selector on multi-capability pages."""
    _load(deps, capability_id)
    if len(deps.available) == 1:
        return None  # stream_turn announces the preloaded capability
    deps.preloaded, deps.routed, deps.resumed = False, True, True
    return _routed(message, deps, history, model, usage, settings)


def _load(deps: AgentDeps, capability_id: str) -> None:
    deps.selected, deps.preloaded = deps.available[capability_id], True


def _selected(deps: AgentDeps) -> dict[str, Any]:
    return sse_event("capability_selected", {"capabilityId": deps.selected.id, "title": deps.selected.title})


async def _routed(message, deps, history, model, usage, settings):
    yield _selected(deps)
    async for item in stream_turn(message, deps, history, model, usage, settings):
        yield item


async def _planned(message, deps, history, model, usage, settings):
    yield _selected(deps)
    async for item in planned.stream_path(message, deps, history, model, usage, settings):
        yield item


async def _transcript(ctx, question):
    return [("learning_get_lesson_transcript", {}, await learning_get_lesson_transcript(ctx))]


async def _lab(ctx, question):
    return [("learning_get_lab_context", {}, await learning_get_lab_context(ctx))]


async def _guides(ctx, question):
    calls = [("search_product_guides", {"question": question}, await search_product_guides(ctx, question))]
    if evidence.asks_rule(ctx.deps.question):
        calls.append(("search_guide_policy", {"question": question}, await search_guide_policy(ctx, question)))
    return calls


async def _courses(ctx, question):
    return [("learning_search_courses", {"query": question}, await learning_search_courses(ctx, question))]


async def _overview(ctx, question):
    return [("learning_get_my_learning_overview", {}, await learning_get_my_learning_overview(ctx))]


async def _attempts(ctx, question):
    """The attempts at the quiz on screen, and the questions of the latest one that may be reviewed."""
    listed = await learning_get_my_quiz_attempts(ctx)
    calls = [("learning_get_my_quiz_attempts", {}, listed)]
    latest = next((a for a in listed["attempts"] if a["reviewAllowed"]), None)
    if latest:
        review = await learning_get_quiz_attempt_review(ctx, latest["attemptId"])
        calls.append(("learning_get_quiz_attempt_review", {"attempt_id": latest["attemptId"]}, review))
    return calls


# what each capability would ask for first, fetched by code so the model does not spend a request on it
FETCHERS = {modes.TUTOR_CAPABILITY: _transcript, lab_tutor.id: _lab, course_search.id: _courses,
            progress_coach.id: _overview, quiz_review.id: _attempts, "learner.product_guide": _guides}
# their answers must rest on what was read this turn
READ_EACH_TURN = frozenset({modes.TUTOR_CAPABILITY, lab_tutor.id, "learner.product_guide"})


async def _prefetched(fetch, question, message, deps, history, model, usage, settings):
    yield _selected(deps)
    log = CallLog(deps)
    try:
        calls = await fetch(RunContext(deps=deps, model=model, usage=usage), question)
    except ModelRetry:
        # the data cannot be read up front: the agent finds out why
        async for item in stream_turn(message, deps, history, model, usage, settings):
            yield item
        return
    for name, args, result in calls:
        for event in log.add(name, args, result):
            yield event
    fetched = log.messages(message)
    async for item in stream_turn(None, deps, [*history, *fetched], model, usage, settings):
        if isinstance(item, TurnResult):
            # the stored turn keeps the prompt and the fetched calls, as if the agent had made them
            item = replace(item, new_messages=fetched + list(item.new_messages))
        yield item


def _checked_policy_answer(ctx: RunContext[None], output: str, capability, fetched: list, reply_language) -> str:
    """The writer's answer held to the passages it was given."""
    if not output.strip():
        raise ModelRetry("Reply to the user in text.")
    last_try = ctx.retry >= ctx.max_retries
    if raw_call(output):
        if last_try:
            return language.POLICY_UNAVAILABLE.text(reply_language)
        raise ModelRetry("You have no tools here. Write only the answer, in plain text.")
    correction = capability.answer_check(output, fetched)
    if isinstance(correction, Correction):
        if last_try:
            return correction.resolve(reply_language)
        correction = correction.message
    if correction:
        raise ModelRetry(correction)
    return output


async def _compose_policy(question, message, deps, history, model, usage, settings):
    capability = deps.selected
    yield _selected(deps)
    log = CallLog(deps)
    data = await knowledge_search_policy(RunContext(deps=deps, model=model, usage=usage), question)
    for event in log.add("knowledge_search_policy", {"question": question}, data):
        yield event
    fetched = log.messages(message)
    if not data.get("passages"):
        answer = (language.POLICY_UNAVAILABLE if data.get("error") else language.POLICY_MISSING).text(deps.reply_language)
        yield sse_event("text_delta", {"delta": answer})
        yield TurnResult(answer=answer, new_messages=fetched + [ModelResponse(parts=[TextPart(content=answer)])],
                         capability_id=capability.id, input_tokens=usage.input_tokens or 0,
                         output_tokens=usage.output_tokens or 0)
        return

    writer = Agent(output_type=str, retries=1, instructions=prompts.instructions(deps, tools=False) + (
        "\n\nThe policy search already ran; its result is in <data> in the user's message. Answer from it only."))

    def held_to_the_passages(ctx: RunContext[None], output: str) -> str:
        return _checked_policy_answer(ctx, output, capability, fetched, deps.reply_language)

    writer.output_validator(held_to_the_passages)
    prompt = f"{message}\n\n<data source=\"knowledge_search_policy\">\n{json.dumps(data, ensure_ascii=False)}\n</data>"
    result = await writer.run(prompt, model=model, message_history=list(history), usage=usage,
                              model_settings=settings or model_settings(), usage_limits=usage_limits([capability]))
    yield sse_event("text_delta", {"delta": result.output})
    # Persist the validated answer even when the last raw model output was rejected.
    last = result.new_messages()[-1]
    new_messages = fetched + [ModelResponse(parts=[TextPart(content=result.output)], usage=last.usage,
                                            finish_reason=last.finish_reason)]
    yield TurnResult(answer=result.output, new_messages=new_messages, capability_id=capability.id,
                     input_tokens=usage.input_tokens or 0, output_tokens=usage.output_tokens or 0,
                     context_tokens=context_tokens(new_messages))
