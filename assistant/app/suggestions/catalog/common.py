"""What every background kind shares: its kill switch, the internal reads, untrusted input, one bounded model call."""

import json
from typing import Any

from pydantic_ai import FunctionToolset
from pydantic_ai.usage import UsageLimits

from app.agent.registry import Capability, LegalClass, Persona, RiskTier, registry
from app.core.config import settings
from app.llm.gateway import writer_settings
from app.security.untrusted import untrusted
from app.suggestions.kinds import SkipSuggestion
from app.tools.http import ToolHttpError
from app.tools.internal import internal_get


LEARNING_INTERNAL = "cinx-learning-internal"
# input text past this is cut, so one huge submission cannot take the whole context
MAX_INPUT_CHARS = 40_000
# thinking included: a reasoning model cut a 20-item course check off at 3000
MAX_OUTPUT_TOKENS = 8000


def register_switch(capability_id: str, persona: Persona, title: str, description: str,
                    risk: RiskTier = RiskTier.LOW, legal_class: LegalClass = LegalClass.STANDARD,
                    enabled_by_default: bool = True) -> Capability:
    """A capability with no placement: never offered in a chat, it exists for the admin's on/off switch."""
    return registry.register(Capability(
        id=capability_id, persona=persona, title=title, description=description, instructions="",
        toolset=FunctionToolset([], id=capability_id), placements=frozenset(), risk=risk, legal_class=legal_class,
        enabled_by_default=enabled_by_default,
    ))


async def read_learning(path: str) -> Any:
    """A learning /internal read with the service token; a subject that is gone ends the suggestion, not the retry."""
    try:
        return await internal_get(settings.LEARNING_SERVICE_BASE_URL, LEARNING_INTERNAL, path)
    except ToolHttpError as exc:
        if exc.status == 404:
            raise SkipSuggestion("GONE") from exc
        raise


def untrusted_json(data: Any, source: str) -> str:
    """User-written data as one untrusted block, cut to MAX_INPUT_CHARS."""
    text = json.dumps(data, ensure_ascii=False, default=str)
    if len(text) > MAX_INPUT_CHARS:
        text = text[:MAX_INPUT_CHARS] + " …(cut)"
    return untrusted(text, source)


def run_settings(model) -> dict:
    return writer_settings(model, MAX_OUTPUT_TOKENS)


def run_limits() -> UsageLimits:
    """The weighted-credit cap of one run, as tokens: a run that grows past it stops instead of spending on."""
    return UsageLimits(request_limit=3, total_tokens_limit=settings.SUGGESTION_RUN_CREDIT_CAP * 1000)
