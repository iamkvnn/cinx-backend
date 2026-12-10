"""Reads of other services' /internal APIs with the assistant's own service token (admin copilot)."""

from typing import Any

import httpx

from app.core.http_clients import internal_get as _internal_get
from app.core.config import settings
from app.security.service_token import service_access_token
from app.tools.http import ToolHttpError


async def internal_get(base_url: str, audience: str, path: str, params: dict[str, Any] | None = None,
                       transport: httpx.AsyncBaseTransport | None = None) -> Any:
    """GET an internal endpoint; the caller has already checked the admin's permission and MFA."""
    token = await service_access_token(audience)
    try:
        response = await _internal_get(base_url, token, path, params=params, transport=transport,
                                       timeout=settings.LEARNING_INTERNAL_TIMEOUT_SECONDS)
    except httpx.HTTPError as exc:
        raise ToolHttpError(503, "UPSTREAM_UNAVAILABLE", f"{base_url} is unreachable", True) from exc
    if response.status_code >= 400:
        raise ToolHttpError(response.status_code, "UPSTREAM_REFUSED", f"internal call answered {response.status_code}",
                            response.status_code >= 500)
    body = response.json()
    if isinstance(body, dict) and "data" in body and "success" in body:
        return {"data": body["data"], "meta": body["meta"]} if "meta" in body else body["data"]
    return body
