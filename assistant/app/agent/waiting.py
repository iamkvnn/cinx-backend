"""Where a turn ends without another model call.

A card that waits for the instructor: after a question or an outline is on screen there is nothing left to say. The
next model call would only write a closing sentence, and a thinking model has spent its whole output budget on it.

A link card that follows the answer: a model that wrote its answer and then called share_link has nothing left to
write either. A small model asked to go on fills its output budget with blank lines.
"""

import re
from typing import Any

from pydantic_ai import RunContext
from pydantic_ai.capabilities import AbstractCapability
from pydantic_ai.exceptions import SkipModelRequest
from pydantic_ai.messages import ModelMessage, ModelResponse, TextPart

from app.agent.turns import returned

# what the conversation's history keeps in place of the model's closing sentence; never shown to the user
WAITING_NOTE = "(Waiting for the instructor's answer.)"


class EndAtWaitingCard(AbstractCapability[Any]):
    async def before_model_request(self, ctx: RunContext[Any], request_context):
        if getattr(ctx.deps, "waiting", False):
            # an empty reply would be retried as "no answer": the note is the reply, and it costs no tokens
            raise SkipModelRequest(ModelResponse(parts=[TextPart(WAITING_NOTE)]))
        return request_context


# what a local model's chat template leaves in the text when it leaks a control token, e.g. "<channel|>"
_CONTROL_TOKEN = re.compile(r"<[^<>\n]{0,40}\|>|<\|[^<>\n]{0,40}>")


class EndAfterAnsweredLink(AbstractCapability[Any]):
    async def before_model_request(self, ctx: RunContext[Any], request_context):
        if getattr(ctx.deps, "closed", False):
            # the answer taken at the link was sent back by a check: this time the model writes it
            ctx.deps.closed = False
            return request_context
        answer = answer_before_the_link(request_context.messages)
        if answer:
            ctx.deps.closed = True
            raise SkipModelRequest(ModelResponse(parts=[TextPart(answer)]))
        return request_context


def answer_before_the_link(messages: list[ModelMessage]) -> str:
    """The text of the latest reply when all it then did was show link cards, each of which went up; else empty."""
    if len(messages) < 2 or messages[-2].kind != "response" or messages[-1].kind != "request":
        return ""
    reply, results = messages[-2], messages[-1]
    calls = [part for part in reply.parts if part.part_kind == "tool-call"]
    if not calls or any(call.tool_name != "share_link" for call in calls):
        return ""
    shown = [part for part in results.parts if part.part_kind == "tool-return"]
    if len(shown) != len(calls) or not all(
            returned(part) and isinstance(part.content, dict) and part.content.get("status") == "LINK" for part in shown):
        return ""
    text = "".join(part.content for part in reply.parts if part.part_kind == "text")
    return _CONTROL_TOKEN.sub("", text).replace("\u200d", "").strip()
