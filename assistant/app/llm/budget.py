"""Bound each model request, including follow-up calls made after tools."""
from contextlib import asynccontextmanager

from pydantic_ai.models.wrapper import WrapperModel
from pydantic_core import to_json

from app.core.config import settings
from app.core.problem import ProblemDetailException


def estimate(value) -> int:
    """Approximate text tokens, counting Unicode characters, including compact JSON."""
    text = value if isinstance(value, str) else to_json(value, serialize_unknown=True).decode("utf-8")
    return (len(text) + 2) // 3


def _tool_schemas(model, options, parameters):
    # Keep provider-specific adapters local to the pinned pydantic-ai version.
    # Use the same transformed schemas and visibility as the provider request.
    if model is not None:
        options, parameters = model.prepare_request(options, parameters)
    tools = parameters.declared_tool_defs.values()
    kind = type(model).__name__
    if kind == "OpenAIChatModel":
        return [model._map_tool_definition(t, options or {}) for t in tools]
    if kind == "OpenAIResponsesModel":
        return [model._map_tool_definition(t, visibility=parameters.visibility_of(t.name)) for t in tools]
    if kind == "AnthropicModel":
        return [model._map_tool_definition(t, options or {}, visibility=parameters.visibility_of(t.name)) for t in tools]
    if kind == "GoogleModel":
        from pydantic_ai.models.google import _function_declaration_from_tool

        return [{"functionDeclarations": [_function_declaration_from_tool(t)]} for t in tools]
    return [{"name": t.name, "description": t.description, "parameters": t.parameters_json_schema} for t in tools]


def _part_cost(part) -> int:
    # Omit SDK metadata (timestamps, Python class names, trace IDs).
    body = getattr(part, "content", getattr(part, "args", None))
    return estimate(body) + estimate(getattr(part, "tool_name", "")) + estimate(getattr(part, "tool_call_id", ""))


def capped(options, window):
    """The settings with an output of at most a quarter of the window, so a small model keeps room for its input."""
    asked = (options or {}).get("max_tokens") or settings.LLM_MAX_OUTPUT_TOKENS
    return {**(options or {}), "max_tokens": min(asked, window // 4)}


def fit(messages, window, options, parameters, model=None):
    output = (options or {}).get("max_tokens") or settings.LLM_MAX_OUTPUT_TOKENS
    schemas = _tool_schemas(model, options, parameters)
    available = window - output - estimate(schemas) - max(256, window // 20)
    costs = [12 + estimate(getattr(m, "instructions", "") or "") +
             sum(_part_cost(p) for p in m.parts) for m in messages]
    # Never split a tool exchange or drop the latest user request.
    starts = [i for i, m in enumerate(messages) if any(p.part_kind == "user-prompt" for p in m.parts)]
    total = sum(costs)
    if total <= available:
        return messages
    # Subtract each discarded turn once, even for long histories.
    for previous, start in zip(starts, starts[1:]):
        total -= sum(costs[previous:start])
        if total <= available:
            return messages[:starts[0]] + messages[start:]
    raise ProblemDetailException(413, "CONTEXT_LIMIT", "The current request exceeds the model context window")


class BudgetModel(WrapperModel):
    def __init__(self, wrapped, window, check=None):
        super().__init__(wrapped)
        self.window = window
        self.check = check

    async def request(self, messages, model_settings, model_request_parameters):
        if self.check:
            await self.check()
        model_settings = capped(model_settings, self.window)
        batch = fit(messages, self.window, model_settings, model_request_parameters, self.wrapped)
        return await self.wrapped.request(batch, model_settings, model_request_parameters)

    @asynccontextmanager
    async def request_stream(self, messages, model_settings, model_request_parameters, run_context=None):
        if self.check:
            await self.check()
        model_settings = capped(model_settings, self.window)
        batch = fit(messages, self.window, model_settings, model_request_parameters, self.wrapped)
        async with self.wrapped.request_stream(batch, model_settings, model_request_parameters, run_context) as stream:
            yield stream
