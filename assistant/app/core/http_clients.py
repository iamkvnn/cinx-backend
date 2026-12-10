"""Long-lived HTTP clients, so a call to another service reuses a connection instead of opening one.

A client belongs to the event loop it was made on, and DBOS workflows run on loops of their own, so the clients are
kept per loop and per base URL.
"""

import asyncio
import weakref
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any

import httpx

from app.core.logging import outbound_trace_headers

_clients: "weakref.WeakKeyDictionary[asyncio.AbstractEventLoop, dict[str, httpx.AsyncClient]]" = weakref.WeakKeyDictionary()


def shared_client(base_url: str = "") -> httpx.AsyncClient:
    """The running loop's client for this base URL. Give each request its own ``timeout``."""
    per_loop = _clients.setdefault(asyncio.get_running_loop(), {})
    client = per_loop.get(base_url)
    if client is None or client.is_closed:
        client = httpx.AsyncClient(base_url=base_url)
        per_loop[base_url] = client
    return client


@asynccontextmanager
async def client_for(base_url: str = "", transport: httpx.AsyncBaseTransport | None = None) -> AsyncIterator[httpx.AsyncClient]:
    """The shared client; with a ``transport`` (tests), a throwaway client over it."""
    if transport is None:
        yield shared_client(base_url)
        return
    async with httpx.AsyncClient(base_url=base_url, transport=transport) as client:
        yield client


async def internal_get(base_url: str, token: str, path: str, *, timeout: float, params: dict[str, Any] | None = None,
                       accept: str | None = "application/json",
                       transport: httpx.AsyncBaseTransport | None = None) -> httpx.Response:
    """GET an ``/internal`` endpoint with a service token and the trace headers; the caller reads the answer.

    Raises ``httpx.HTTPError`` when the service cannot be reached.
    """
    headers = {"Authorization": f"Bearer {token}", **outbound_trace_headers()}
    if accept:
        headers["Accept"] = accept
    async with client_for(base_url, transport) as client:
        return await client.get(path, params={k: v for k, v in (params or {}).items() if v is not None},
                                headers=headers, timeout=timeout)


async def close_all() -> None:
    """Closes the running loop's clients, at shutdown."""
    per_loop = _clients.pop(asyncio.get_running_loop(), {})
    for client in per_loop.values():
        await client.aclose()
