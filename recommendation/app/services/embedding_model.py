from functools import lru_cache
from typing import Iterable

from openai import OpenAI

from app.core.config import settings


@lru_cache(maxsize=1)
def get_embedding_client() -> OpenAI:
    """OpenAI-compatible /v1/embeddings client (Ollama, vLLM, TEI or a hosted provider)."""
    return OpenAI(
        base_url=settings.EMBEDDING_BASE_URL,
        api_key=settings.EMBEDDING_API_KEY or "unused",
        timeout=settings.EMBEDDING_TIMEOUT_SECONDS,
        max_retries=2,
    )


QUERY_CACHE_SIZE = 512
# A caller is waiting on a query and can do without it, so it gets one short attempt.
QUERY_TIMEOUT_SECONDS = 5.0


def embed_query(text: str) -> list[float]:
    return list(_cached_query_embedding(str(text or "")))


@lru_cache(maxsize=QUERY_CACHE_SIZE)
def _cached_query_embedding(text: str) -> tuple[float, ...]:
    # Repeated searches and goals skip the server; a tuple keeps the cached value immutable.
    return tuple(embed_texts([text], is_query=True)[0])


def embed_documents(texts: Iterable[str]) -> list[list[float]]:
    return embed_texts(texts, is_query=False)


def embed_texts(texts: Iterable[str], is_query: bool = False) -> list[list[float]]:
    values = [str(text or "") or " " for text in texts]
    if is_query and settings.EMBEDDING_QUERY_INSTRUCTION:
        values = [f"Instruct: {settings.EMBEDDING_QUERY_INSTRUCTION}\nQuery: {value}" for value in values]
    client = get_embedding_client()
    if is_query:
        client = client.with_options(max_retries=0, timeout=QUERY_TIMEOUT_SECONDS)
    vectors: list[list[float]] = []
    size = max(1, settings.EMBEDDING_BATCH_SIZE)
    for start in range(0, len(values), size):
        response = client.embeddings.create(model=settings.EMBEDDING_MODEL_NAME, input=values[start:start + size])
        vectors.extend(item.embedding for item in sorted(response.data, key=lambda item: item.index))
    return vectors
