"""Where a turn stops asking the model for more.

A card that waits for the instructor: after a question or an outline is on screen there is nothing left to say. The
next model call would only write a closing sentence, and a thinking model has spent its whole output budget on it.

A model that repeats itself: a thinking model can call the same tool again and again until the turn's caps, so the
reply after two identical calls gets no tools.

A capability at its own step limit: the run allows the largest limit on the page, so the chosen capability's own
limit is held here, by leaving it one last request without tools.
"""

from dataclasses import replace
from typing import Any

from pydantic_ai import RunContext
from pydantic_ai.capabilities import AbstractCapability
from pydantic_ai.exceptions import SkipModelRequest
from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart

from app.core.config import settings
from app.core.metrics import TOOLS_WITHDRAWN

# what the conversation's history keeps in place of the model's closing sentence; never shown to the user
WAITING_NOTE = "(Waiting for the instructor's answer.)"


class EndAtWaitingCard(AbstractCapability[Any]):
    async def before_model_request(self, ctx: RunContext[Any], request_context):
        if getattr(ctx.deps, "waiting", False):
            # an empty reply would be retried as "no answer": the note is the reply, and it costs no tokens
            raise SkipModelRequest(ModelResponse(parts=[TextPart(WAITING_NOTE)]))
        return request_context


class StopRepeating(AbstractCapability[Any]):
    async def before_model_request(self, ctx: RunContext[Any], request_context):
        if repeats(request_context.messages):
            _withdraw_tools(request_context, "repeating")
        return request_context


class StopAtStepLimit(AbstractCapability[Any]):
    async def before_model_request(self, ctx: RunContext[Any], request_context):
        selected = getattr(ctx.deps, "selected", None)
        if selected and ctx.usage.requests >= (selected.max_model_requests or settings.AGENT_MAX_MODEL_REQUESTS) - 1:
            _withdraw_tools(request_context, "step_limit")
        return request_context


def _withdraw_tools(request_context, reason: str) -> None:
    params = request_context.model_request_parameters
    request_context.model_request_parameters = replace(params, function_tools=[])
    TOOLS_WITHDRAWN.labels(reason).inc()


def repeats(messages: list[ModelMessage]) -> bool:
    """The last two replies made exactly the same tool calls, and nothing the user said came between them."""
    if len(messages) < 4 or any(part.part_kind == "user-prompt" for part in messages[-3].parts):
        return False
    last, before = ([(part.tool_name, part.args_as_json_str()) for part in message.parts if part.part_kind == "tool-call"]
                    for message in (messages[-2], messages[-4]))
    return bool(last) and last == before
