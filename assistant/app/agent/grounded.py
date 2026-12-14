"""Lane A: code picks the capability and fetches what it surely needs, so the model is called less.

- A policy question: search, then one call that writes the answer from the passages, held to the capability's check.
- A question about the lesson on screen: its transcript is in the turn before the agent's first step.
- A new learning path, with lane B on: planned in two calls and written by code (agent/planned.py).
- Anything else routed: the agent starts with that capability loaded and may still switch.

A conversation that stays in its capability, and anything the router could not decide, runs the agent unchanged.
"""

import json
import re
from collections.abc import AsyncIterator, Sequence
from dataclasses import replace
from typing import Any

from pydantic_ai import Agent, ModelRetry, RunContext, RunUsage
from pydantic_ai.messages import ModelMessage
from pydantic_ai.models import Model
from pydantic_ai.settings import ModelSettings

from app.agent import modes, planned, prompts, router
from app.agent.answers import CallLog, sse_event
from app.agent.deps import AgentDeps
from app.agent.persona import Persona
from app.agent.registry import Correction
from app.agent.runtime import TurnResult, context_tokens, stream_turn, usage_limits
from app.capabilities.learner.catalog_tools import learning_search_courses
from app.capabilities.learner.coach import learning_get_my_learning_overview, progress_coach
from app.capabilities.learner.course_search import course_search
from app.capabilities.learner.learning_path import learning_path
from app.capabilities.learner.policy_qa import knowledge_search_policy, policy_qa
from app.capabilities.learner.quiz_review import (
    learning_get_my_quiz_attempts,
    learning_get_quiz_attempt_review,
    quiz_review,
)
from app.capabilities.learner.tutor import learning_get_lesson_transcript
from app.core.metrics import TURN_ROUTE_OVERRIDDEN
from app.knowledge.embedder import EmbeddingError
from app.llm.gateway import model_settings

# words that send a tutor question beyond the lesson on screen, so the agent searches for itself
COURSE_WIDE = re.compile(r"bài nào|khoá này|khóa này|trong khoá|trong khóa|ở đâu|phút thứ|which lesson|this course",
                         re.IGNORECASE)


async def stream_lanes(message: str, deps: AgentDeps, history: Sequence[ModelMessage], model: Model, usage: RunUsage,
                       settings: ModelSettings | None = None, *, embedder) -> AsyncIterator[dict[str, Any] | TurnResult]:
    """stream_turn with a head start for the learner; same events, same result."""
    lane = None
    if deps.persona is Persona.LEARNER:
        lane = await _lane(message, deps, history, model, usage, settings, embedder)
    run = lane or stream_turn(message, deps, history, model, usage, settings)
    head_start = deps.selected.id if lane and deps.selected else None
    async for item in run:
        if head_start and isinstance(item, TurnResult) and item.capability_id != head_start:
            TURN_ROUTE_OVERRIDDEN.labels(head_start, item.capability_id or "none").inc()
        yield item


async def _lane(message, deps, history, model, usage, settings, embedder):
    """The run that replaces the plain agent turn, or None."""
    current = deps.selected.id if deps.selected else None
    if deps.mode:
        return None
    route = await router.route(message, deps.available, deps.placement.value, current, embedder, model, usage,
                               settings or model_settings(), usage_limits(deps.available.values()))
    picked = route.capability_id
    new_path = False
    if picked == learning_path.id:
        try:
            new_path = await planned.wants_new_path(message, deps, embedder)
        except EmbeddingError:
            new_path = False
    if picked is None or (history and picked == current and not new_path):
        return None
    on_screen = picked == modes.TUTOR_CAPABILITY and deps.context.lessonId and not COURSE_WIDE.search(message)
    fetch = _transcript if on_screen else FETCHERS.get(picked)
    if route.how == "single" and not (fetch or new_path) and picked != policy_qa.id:
        return None
    if not await _load(deps, picked):
        return None
    if picked == policy_qa.id:
        return _compose_policy(message, deps, history, model, usage, settings)
    # a head start, not a lock: select_capability stays, so the agent can correct a wrong route
    deps.preloaded, deps.routed = False, True
    if new_path:
        return _planned(message, deps, history, model, usage, settings)
    if fetch:
        return _prefetched(fetch, message, deps, history, model, usage, settings)
    return _routed(message, deps, history, model, usage, settings)


async def _load(deps: AgentDeps, capability_id: str) -> bool:
    capability = deps.available[capability_id]
    if capability.id not in deps.admitted:
        if not await deps.admit(capability):
            return False
        deps.admitted.add(capability.id)
    deps.selected, deps.preloaded = capability, True
    return True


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


async def _transcript(ctx, message):
    return [("learning_get_lesson_transcript", {}, await learning_get_lesson_transcript(ctx))]


async def _courses(ctx, message):
    return [("learning_search_courses", {"query": message}, await learning_search_courses(ctx, message))]


async def _overview(ctx, message):
    return [("learning_get_my_learning_overview", {}, await learning_get_my_learning_overview(ctx))]


async def _attempts(ctx, message):
    """The attempts at the quiz on screen, and the questions of the latest one that may be reviewed."""
    listed = await learning_get_my_quiz_attempts(ctx)
    calls = [("learning_get_my_quiz_attempts", {}, listed)]
    latest = next((a for a in listed["attempts"] if a["reviewAllowed"]), None)
    if latest:
        review = await learning_get_quiz_attempt_review(ctx, latest["attemptId"])
        calls.append(("learning_get_quiz_attempt_review", {"attempt_id": latest["attemptId"]}, review))
    return calls


# what each capability would ask for first, fetched by code so the model does not spend a request on it
FETCHERS = {course_search.id: _courses, progress_coach.id: _overview, quiz_review.id: _attempts}


async def _prefetched(fetch, message, deps, history, model, usage, settings):
    yield _selected(deps)
    log = CallLog(deps)
    try:
        calls = await fetch(RunContext(deps=deps, model=model, usage=usage), message)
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


async def _compose_policy(message, deps, history, model, usage, settings):
    capability = deps.selected
    yield _selected(deps)
    log = CallLog(deps)
    data = await knowledge_search_policy(RunContext(deps=deps, model=model, usage=usage), message)
    for event in log.add("knowledge_search_policy", {"question": message}, data):
        yield event
    fetched = log.messages(message)

    def held_to_the_passages(ctx: RunContext[None], output: str) -> str:
        if not output.strip():
            raise ModelRetry("Reply to the user in text.")
        correction = capability.answer_check(output, [*history, *fetched])
        if isinstance(correction, Correction):
            if ctx.retry >= ctx.max_retries:
                return correction.fallback
            correction = correction.message
        if correction:
            raise ModelRetry(correction)
        return output

    writer = Agent(output_type=str, retries=1, instructions=prompts.instructions(deps) + (
        "\n\nThe policy search already ran; its result is in <data> in the user's message. Answer from it only."))
    writer.output_validator(held_to_the_passages)
    prompt = f"{message}\n\n<data source=\"knowledge_search_policy\">\n{json.dumps(data, ensure_ascii=False)}\n</data>"
    result = await writer.run(prompt, model=model, message_history=list(history), usage=usage,
                              model_settings=settings or model_settings(), usage_limits=usage_limits([capability]))
    yield sse_event("text_delta", {"delta": result.output})
    new_messages = fetched + [result.new_messages()[-1]]
    yield TurnResult(answer=result.output, new_messages=new_messages, capability_id=capability.id,
                     input_tokens=usage.input_tokens or 0, output_tokens=usage.output_tokens or 0,
                     context_tokens=context_tokens(new_messages))
