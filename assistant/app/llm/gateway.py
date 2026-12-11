from collections.abc import Callable
from dataclasses import dataclass
from enum import Enum
from functools import lru_cache

from pydantic_ai.models import Model
from pydantic_ai.models.openai import OpenAIChatModel
from pydantic_ai.profiles.openai import OpenAIModelProfile
from pydantic_ai.providers.openai import OpenAIProvider
from pydantic_ai.settings import ModelSettings

from app.core.config import settings


class ModelTier(str, Enum):
    """What a capability asks for; which concrete model serves it is configuration."""

    DEFAULT = "default"
    FAST = "fast"


@lru_cache
def _provider() -> OpenAIProvider:
    # Chat Completions, not the Responses API: vLLM and most hosted providers serve it.
    return OpenAIProvider(base_url=settings.LLM_BASE_URL, api_key=settings.LLM_API_KEY or "unused")


@lru_cache
def model_for(tier: ModelTier) -> Model:
    return model_named(settings.LLM_FAST_MODEL if tier is ModelTier.FAST else settings.LLM_DEFAULT_MODEL)


@lru_cache
def model_named(name: str) -> Model:
    """A model on the same endpoint by name, for a capability configured to use a stronger one."""
    # max_tokens, not max_completion_tokens: vLLM honours both, Ollama only max_tokens
    return OpenAIChatModel(name, provider=_provider(),
                           profile=OpenAIModelProfile(openai_chat_supports_max_completion_tokens=False))


OPENAI_COMPATIBLE = "openai_compatible"
_THINKING = {"off": False, "on": True, "low": "low", "medium": "medium", "high": "high"}


def _anthropic(model_name: str, api_key: str | None, base_url: str | None, http_client) -> Model:
    # imported here: the first-party SDKs are only needed once a catalog entry uses them
    from pydantic_ai.models.anthropic import AnthropicModel
    from pydantic_ai.providers.anthropic import AnthropicProvider

    return AnthropicModel(model_name, provider=AnthropicProvider(api_key=api_key, http_client=http_client))


def _openai(model_name: str, api_key: str | None, base_url: str | None, http_client) -> Model:
    # the Responses API: OpenAI's own reasoning models call tools there at every effort, not on Chat Completions
    from pydantic_ai.models.openai import OpenAIResponsesModel

    return OpenAIResponsesModel(model_name, provider=OpenAIProvider(api_key=api_key, http_client=http_client))


def _google(model_name: str, api_key: str | None, base_url: str | None, http_client) -> Model:
    from pydantic_ai.models.google import GoogleModel
    from pydantic_ai.providers.google import GoogleProvider

    return GoogleModel(model_name, provider=GoogleProvider(api_key=api_key, http_client=http_client))


def _openai_compatible(model_name: str, api_key: str | None, base_url: str | None, http_client) -> Model:
    provider = OpenAIProvider(base_url=base_url, api_key=api_key or "unused", http_client=http_client)
    return OpenAIChatModel(model_name, provider=provider,
                           profile=OpenAIModelProfile(openai_chat_supports_max_completion_tokens=False))


@dataclass(frozen=True)
class _Provider:
    """One provider kind: how its model is built and which settings it takes. A new kind is one row here."""

    make: Callable[..., Model]
    # a vendor's own API (a key per user, no temperature) as against a self-hosted endpoint
    hosted: bool


_PROVIDERS: dict[str, _Provider] = {
    "anthropic": _Provider(_anthropic, hosted=True),
    "openai": _Provider(_openai, hosted=True),
    "google": _Provider(_google, hosted=True),
    OPENAI_COMPATIBLE: _Provider(_openai_compatible, hosted=False),
}
FIRST_PARTY = tuple(kind for kind, provider in _PROVIDERS.items() if provider.hosted)
KINDS = tuple(_PROVIDERS)


def _self_hosted(kind: str) -> bool:
    provider = _PROVIDERS.get(kind)
    return provider is not None and not provider.hosted


def thinking_settings(kind: str, thinking: str | None) -> ModelSettings:
    """A catalog entry's thinking choice in the form its provider reads; empty leaves the provider's default."""
    if thinking not in _THINKING:
        return ModelSettings()
    if _self_hosted(kind):
        # a self-hosted model has no profile saying it thinks, so the unified field would be dropped: say it outright
        return ModelSettings() if thinking == "on" else ModelSettings(openai_reasoning_effort="none" if thinking == "off" else thinking)
    return ModelSettings(thinking=_THINKING[thinking])


def build(kind: str, model_name: str, api_key: str | None, base_url: str | None = None, http_client=None,
          thinking: str | None = None) -> Model:
    """A model of a catalog provider on the given key, carrying its thinking choice. Never cached: a user's key must
    not outlive its request."""
    provider = _PROVIDERS.get(kind)
    if provider is None:
        raise ValueError(f"Unknown provider kind {kind!r}")
    model = provider.make(model_name, api_key, base_url, http_client)
    model._cinx_hosted = provider.hosted  # read by writer_settings, which only receives the model
    chosen = thinking_settings(kind, thinking)
    if chosen:
        # on the model, not the run: the writers that only receive a model then think as the entry says
        model._settings = chosen
    return model


def entry_settings(kind: str, thinking: str | None, max_output_tokens: int | None) -> ModelSettings:
    """What a catalog entry asks of its provider; `thinking` is pydantic-ai's unified field, so it works on all four."""
    chosen = ModelSettings(
        max_tokens=max_output_tokens or settings.LLM_MAX_OUTPUT_TOKENS,
        parallel_tool_calls=True,
        timeout=settings.LLM_TIMEOUT_SECONDS,
    )
    if _self_hosted(kind):
        # first-party reasoning models refuse a temperature; the self-hosted ones keep today's value
        chosen["temperature"] = 0.2
    chosen.update(thinking_settings(kind, thinking))
    return chosen


def writer_settings(model: Model, max_tokens: int, timeout: float | None = None, effort: str = "") -> ModelSettings:
    """A one-shot writer's settings for whichever model it was handed.

    `effort` is the writer's own configured reasoning effort: it is meant for the self-hosted model, so a hosted
    provider's model keeps its catalog entry's thinking instead, and gets no temperature.
    """
    chosen = ModelSettings(max_tokens=max_tokens, parallel_tool_calls=True, timeout=timeout or settings.LLM_TIMEOUT_SECONDS)
    if getattr(model, "_cinx_hosted", False):
        return chosen
    chosen["temperature"] = 0.2
    if effort:
        chosen["openai_reasoning_effort"] = effort
    return chosen


# output budget per reasoning level, as a multiple of a writer's base budget (which fits an answer with little thinking)
_EFFORT_SCALE = {"none": 1, "off": 1, "minimal": 1, "low": 1, "medium": 2, "high": 4}
# a provider's default thinking is unknown: budget it as medium
_DEFAULT_SCALE = 2
MAX_SCALED_TOKENS = 32000


def effort_of(model: Model, effort: str = "") -> str | None:
    """The reasoning level a writer's call runs at, as writer_settings sends it; None when the provider's default applies."""
    if effort and not getattr(model, "_cinx_hosted", False):
        return effort
    chosen = getattr(model, "_settings", None) or {}
    level = chosen.get("openai_reasoning_effort", chosen.get("thinking"))
    if level is False:
        return "none"
    return level if isinstance(level, str) else None


def scaled_tokens(model: Model, max_tokens: int, effort: str = "") -> int:
    """A writer's output budget raised with its reasoning level: thinking and answer share max_tokens."""
    scale = _EFFORT_SCALE.get(effort_of(model, effort) or "", _DEFAULT_SCALE)
    return min(max_tokens * scale, max(max_tokens, MAX_SCALED_TOKENS))


def scaled_writer_settings(model: Model, max_tokens: int, timeout: float | None = None, effort: str = "") -> ModelSettings:
    """writer_settings with `max_tokens` as the budget at little thinking, raised for the level the call runs at."""
    return writer_settings(model, scaled_tokens(model, max_tokens, effort), timeout, effort)


def model_settings() -> ModelSettings:
    return ModelSettings(
        max_tokens=settings.LLM_MAX_OUTPUT_TOKENS,
        temperature=0.2,
        parallel_tool_calls=True,
        timeout=settings.LLM_TIMEOUT_SECONDS,
    )
