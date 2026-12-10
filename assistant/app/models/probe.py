"""Calls that find out whether a key or a model works, before anything depends on it."""

import ipaddress
import socket
import time
from urllib.parse import urlsplit

import httpx
from pydantic_ai import Agent, UsageLimits
from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior

from app.core.http_clients import client_for
from app.core.config import settings
from app.core.problem import ProblemDetailException
from app.models.errors import provider_said
from app.models.service import Resolved
from app.ops.redact import redact

# where each first-party provider lists its models, and how it reads the key: fixed here, never taken from a user
_LISTING = {
    "anthropic": ("https://api.anthropic.com/v1/models", lambda key: {"x-api-key": key, "anthropic-version": "2023-06-01"}),
    "openai": ("https://api.openai.com/v1/models", lambda key: {"Authorization": f"Bearer {key}"}),
    "google": ("https://generativelanguage.googleapis.com/v1beta/models", lambda key: {"x-goog-api-key": key}),
}
_REFUSED = (400, 401, 403)


async def check_key(kind: str, api_key: str, transport: httpx.AsyncBaseTransport | None = None) -> None:
    """One cheap listing call with the key. Raises when the provider refuses it or cannot be reached."""
    url, headers = _LISTING[kind]
    try:
        async with client_for(transport=transport) as client:
            response = await client.get(url, headers=headers(api_key), params={"limit": 1} if kind != "google" else {"pageSize": 1},
                                        timeout=settings.MODEL_KEY_PROBE_SECONDS, follow_redirects=False)
    except httpx.HTTPError as exc:
        raise ProblemDetailException(503, "MODEL_PROVIDER_UNREACHABLE", "The provider could not be reached; try again later",
                                     retryable=True) from exc
    if response.status_code in _REFUSED:
        raise ProblemDetailException(422, "MODEL_KEY_REFUSED", f"The provider refused this key. ({_reason(response)})")
    if response.status_code >= 300:
        raise ProblemDetailException(503, "MODEL_PROVIDER_UNREACHABLE",
                                     f"The provider answered {response.status_code}; try again later", retryable=True)


def _reason(response: httpx.Response) -> str:
    try:
        error = response.json().get("error")
        said = error.get("message") if isinstance(error, dict) else error
    except (ValueError, AttributeError):
        said = None
    return redact(str(said or f"HTTP {response.status_code}"))[:200]


_prober = Agent(output_type=str, instructions="Call the ping tool once, then answer with the single word OK.")


@_prober.tool_plain
def ping() -> str:
    """Answers pong. Call it once."""
    return "pong"


async def probe_model(resolved: Resolved) -> dict:
    """One short run that must call a tool: a model that cannot call tools cannot serve the assistant."""
    started = time.monotonic()
    run_settings = {**(resolved.settings or {}), "max_tokens": 2000, "timeout": 30.0}
    try:
        result = await _prober.run("ping", model=resolved.model, model_settings=run_settings,
                                   usage_limits=UsageLimits(request_limit=3))
    except ModelAPIError as exc:
        return {"ok": False, "reason": provider_said(exc)}
    except UnexpectedModelBehavior as exc:
        return {"ok": False, "reason": f"The model did not complete a tool call: {redact(str(exc))[:200]}"}
    except Exception as exc:  # a probe reports, it never fails the admin's request
        return {"ok": False, "reason": redact(str(exc))[:200]}
    called = any(getattr(part, "tool_name", None) == "ping" for message in result.all_messages() for part in message.parts)
    if not called:
        return {"ok": False, "reason": "The model answered without calling the tool; the assistant needs tool calls"}
    return {"ok": True, "seconds": round(time.monotonic() - started, 1)}


def refuse_private(base_url: str) -> None:
    """An admin-entered server address must be http(s) and, unless the deployment allows it, not on a private network."""
    parts = urlsplit(base_url)
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise ProblemDetailException(422, "MODEL_ENDPOINT_REFUSED", "The address must be an http or https URL")
    if settings.MODEL_ALLOW_PRIVATE_ENDPOINTS:
        return
    try:
        resolved = {info[4][0] for info in socket.getaddrinfo(parts.hostname, None)}
    except OSError as exc:
        raise ProblemDetailException(422, "MODEL_ENDPOINT_REFUSED", "That host does not resolve") from exc
    for address in resolved:
        ip = ipaddress.ip_address(address)
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast or ip.is_unspecified:
            raise ProblemDetailException(422, "MODEL_ENDPOINT_REFUSED", "That address is on a private network")
