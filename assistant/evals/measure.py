"""Counts what an eval spends: model requests, tokens and time."""

import time
from contextlib import asynccontextmanager

from pydantic_ai.models import Model
from pydantic_ai.models.wrapper import WrapperModel

from app.llm import gateway

CALLS: list[tuple[int, int]] = []
_MODELS: dict = {}


class _Counting(WrapperModel):
    async def request(self, messages, model_settings, params):
        response = await super().request(messages, model_settings, params)
        CALLS.append((response.usage.input_tokens or 0, response.usage.output_tokens or 0))
        return response

    @asynccontextmanager
    async def request_stream(self, messages, model_settings, params, run_context=None):
        async with super().request_stream(messages, model_settings, params, run_context) as stream:
            yield stream
        CALLS.append((stream.usage.input_tokens or 0, stream.usage.output_tokens or 0))


def resolver(tier) -> Model:
    if tier not in _MODELS:
        _MODELS[tier] = _Counting(gateway.model_for(tier))
    return _MODELS[tier]


def since(first: int, started: float) -> dict:
    """Seconds, requests and tokens spent after `first` calls and the monotonic time `started`."""
    calls = CALLS[first:]
    return {"seconds": round(time.monotonic() - started, 1), "requests": len(calls),
            "in": sum(c[0] for c in calls), "out": sum(c[1] for c in calls)}
