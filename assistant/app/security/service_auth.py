"""Calls from other CINX services: a client-credentials token minted for the assistant's own internal audience.

The same checks as the Java services' internal decoder: token type, audience, the calling client and an entitlement.
"""

from collections.abc import Awaitable, Callable
from dataclasses import dataclass

import jwt
from anyio import to_thread
from fastapi import Header

from app.core.config import settings
from app.core.problem import ProblemDetailException
from app.security.auth import _jwks
from cinx_auth import tokens
from cinx_auth.claims import is_service_token, string_set_claim


INTERNAL_AUDIENCE = "cinx-assistant-internal"


@dataclass(frozen=True)
class ServiceCaller:
    client_id: str
    permissions: frozenset[str]


def decode_service_token(token: str) -> dict:
    return tokens.decode_access_token(token, _jwks, settings.AUTH_ISSUER_URI, INTERNAL_AUDIENCE,
                                      tokens.SERVICE_TOKEN_REQUIRED)


def service_caller(clients: frozenset[str], permission: str) -> Callable[..., Awaitable[ServiceCaller]]:
    """A FastAPI dependency admitting only these service clients, holding this permission."""

    async def dependency(authorization: str | None = Header(default=None)) -> ServiceCaller:
        token = (authorization or "").removeprefix("Bearer ").strip()
        if not authorization or not authorization.startswith("Bearer ") or not token:
            raise ProblemDetailException(401, "UNAUTHORIZED", "A service token is required")
        try:
            # PyJWKClient fetches keys synchronously on a cache miss
            payload = await to_thread.run_sync(decode_service_token, token)
        except jwt.PyJWTError as exc:
            raise ProblemDetailException(401, "UNAUTHORIZED", "Invalid service token") from exc
        if not is_service_token(payload):
            raise ProblemDetailException(401, "UNAUTHORIZED", "A service token is required")
        caller = ServiceCaller(str(payload["client_id"]), string_set_claim(payload, "entitlements"))
        if caller.client_id not in clients or permission not in caller.permissions:
            raise ProblemDetailException(403, "FORBIDDEN", "This service may not call this operation")
        return caller

    return dependency
