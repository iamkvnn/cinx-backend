import asyncio
import time


from app.core.config import settings
from app.core.http_clients import shared_client


# audience -> (expires at, token); each internal API wants its own audience
_tokens: dict[str, tuple[float, str]] = {}
# one lock per audience: a slow request for one audience never holds up a cached token of another
_locks: dict[str, asyncio.Lock] = {}


def _fresh(audience: str) -> str | None:
    cached = _tokens.get(audience)
    return cached[1] if cached and cached[0] > time.monotonic() else None


async def service_access_token(audience: str = "cinx-auth-internal") -> str:
    """Client-credentials token of cinx-assistant-service, for the auth and learning internal APIs."""
    token = _fresh(audience)
    if token:
        return token
    async with _locks.setdefault(audience, asyncio.Lock()):
        # whoever held the lock may have fetched it
        token = _fresh(audience)
        if token:
            return token
        response = await shared_client().post(
            settings.AUTH_TOKEN_URI,
            data={
                "grant_type": "client_credentials",
                "client_id": settings.SERVICE_CLIENT_ID,
                "client_secret": settings.SERVICE_CLIENT_SECRET,
                "audience": audience,
            },
            timeout=settings.AUTH_INTERNAL_TIMEOUT_SECONDS,
        )
        response.raise_for_status()
        body = response.json()
        _tokens[audience] = (time.monotonic() + max(1.0, float(body.get("expires_in", 60)) - 5.0), body["access_token"])
        return body["access_token"]
