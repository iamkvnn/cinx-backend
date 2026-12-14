"""Which capability a message asks for, decided by code where it can be: example phrases and embeddings.

In order: the only capability of the page; a clear winner among the examples; where the conversation already is; the
page's own capability; one model call. Any failure leaves the choice to the agent.
"""

import logging
from dataclasses import dataclass

from pydantic import BaseModel
from pydantic_ai import RunUsage, UsageLimits
from pydantic_ai.models import Model
from pydantic_ai.settings import ModelSettings

from app.agent import modes
from app.agent.persona import Placement
from app.agent.registry import Capability
from app.core.metrics import TURN_ROUTE
from app.llm import structured

logger = logging.getLogger(__name__)

# how far the best capability must be ahead of the next one; measured on bge-m3, measure again for another model
MARGIN = 0.06
PAGE_DEFAULT = {Placement.LESSON_PLAYER.value: modes.TUTOR_CAPABILITY}
# (embedding model, capability id) -> the vectors of its examples
_vectors: dict[tuple[str, str], list[list[float]]] = {}


@dataclass(frozen=True)
class Route:
    """capability_id is None when nothing was picked; `how` says which rule decided."""

    capability_id: str | None
    how: str
    # the example of that capability closest to the message, when embeddings were read
    example: str | None = None


class _Pick(BaseModel):
    capability_id: str


async def route(message: str, available: dict[str, Capability], placement: str, last: str | None, embedder,
                model: Model, usage: RunUsage, settings: ModelSettings | None = None,
                limits: UsageLimits | None = None) -> Route:
    try:
        chosen = await _route(message, available, placement, last, embedder, model, usage, settings, limits)
    except Exception:
        logger.warning("Routing failed, the agent picks", exc_info=True)
        chosen = Route(None, "failed")
    TURN_ROUTE.labels(how=chosen.how).inc()
    return chosen


async def scores(message: str, capabilities: list[Capability], embedder) -> list[tuple[float, str, str]]:
    """(similarity of the closest example, capability id, that example), best first."""
    listed = [c for c in capabilities if c.examples]
    missing = [c for c in listed if (embedder.model, c.id) not in _vectors]
    if missing:
        vectors = iter(await embedder.embed([text for c in missing for text in c.examples]))
        for capability in missing:
            _vectors[embedder.model, capability.id] = [next(vectors) for _ in capability.examples]
    query = await embedder.embed_query(message)
    return sorted((max((_dot(query, vector), c.id, text) for vector, text in zip(_vectors[embedder.model, c.id], c.examples))
                   for c in listed), reverse=True)


def _dot(a: list[float], b: list[float]) -> float:
    # embedding vectors come back unit length, so the dot product is the cosine
    return sum(x * y for x, y in zip(a, b))


async def _route(message, available, placement, last, embedder, model, usage, settings, limits) -> Route:
    ids = list(available)
    if len(ids) == 1:
        return Route(ids[0], "single")
    ranked = await scores(message, list(available.values()), embedder)
    if ranked:
        top, best, example = ranked[0]
        if top > 0 and top - (ranked[1][0] if len(ranked) > 1 else 0.0) >= MARGIN:
            return Route(best, "embedding", example)
    if last in ids:
        return Route(last, "keep")
    if PAGE_DEFAULT.get(placement) in ids:
        return Route(PAGE_DEFAULT[placement], "page")
    listed = "\n".join(f"- {c.id}: {c.title}. {c.description}" for c in available.values())
    picked = await structured.ask(
        model, _Pick, "Pick the one capability that fits the user's message, from this list:\n" + listed +
        "\nUse the id exactly as listed, or none for small talk or a request none of them fits.",
        message, usage=usage, model_settings=settings, usage_limits=limits)
    return Route(picked.capability_id if picked.capability_id in ids else None, "model")
