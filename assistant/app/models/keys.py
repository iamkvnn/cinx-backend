"""A user's own API keys: probed before they are stored, sealed at rest, never returned."""

import uuid
from typing import Any

import httpx
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.problem import ProblemDetailException
from app.llm.gateway import FIRST_PARTY
from app.models.entities import ModelEntry, ModelProvider, UserModelKey, UserModelPreference
from app.models.probe import check_key
from app.models.service import AUTO, utcnow
from app.models.vault import Vault, last4
from app.sessions.entities import AgentSession

_LABELS = {"anthropic": "Claude (Anthropic)", "openai": "ChatGPT (OpenAI)", "google": "Gemini (Google)"}
MAX_KEY_CHARS = 400


class KeyService:
    def __init__(self, db: AsyncSession, vault: Vault | None = None, transport: httpx.AsyncBaseTransport | None = None):
        self.db = db
        self.vault = vault or Vault()
        self.transport = transport

    async def _labels(self) -> dict[str, str]:
        rows = (await self.db.scalars(select(ModelProvider).where(ModelProvider.kind.in_(FIRST_PARTY)))).all()
        return {**_LABELS, **{row.kind: row.label for row in rows}}

    async def listing(self, user_id: str) -> dict[str, Any]:
        keys = {key.provider_kind: key for key in (await self.db.scalars(
            select(UserModelKey).where(UserModelKey.user_id == user_id))).all()}
        labels = await self._labels()
        return {"available": self.vault.configured,
                "items": [view(kind, labels[kind], keys.get(kind)) for kind in FIRST_PARTY]}

    async def save(self, user_id: str, kind: str, api_key: str) -> dict[str, Any]:
        """Probe the key with its provider, then store it sealed; a key that is refused is not stored."""
        _known(kind)
        secret = api_key.strip()
        # sealing first would store nothing either, but an unconfigured vault should say so before the provider is called
        sealed = self.vault.seal(secret, user_id, kind)
        await check_key(kind, secret, self.transport)
        key = (await self.db.scalars(select(UserModelKey).where(
            UserModelKey.user_id == user_id, UserModelKey.provider_kind == kind))).one_or_none()
        if key is None:
            key = UserModelKey(id=str(uuid.uuid4()), user_id=user_id, provider_kind=kind, created_at=utcnow())
            self.db.add(key)
        key.key_cipher, key.key_last4, key.status, key.validated_at = sealed, last4(secret), "VALID", utcnow()
        await self.db.commit()
        return view(kind, (await self._labels())[kind], key)

    async def delete(self, user_id: str, kind: str) -> None:
        _known(kind)
        key = (await self.db.scalars(select(UserModelKey).where(
            UserModelKey.user_id == user_id, UserModelKey.provider_kind == kind))).one_or_none()
        if key is not None:
            # A later re-connect must not silently reactivate old own-key conversations.
            ids = await self.db.scalars(select(ModelEntry.id).join(
                ModelProvider, ModelEntry.provider_id == ModelProvider.id
            ).where(ModelProvider.kind == kind))
            refs = [f"own:{entry_id}" for entry_id in ids]
            if refs:
                await self.db.execute(update(AgentSession).where(
                    AgentSession.user_id == user_id, AgentSession.model_ref.in_(refs)
                ).values(model_ref=AUTO))
                await self.db.execute(update(UserModelPreference).where(
                    UserModelPreference.user_id == user_id, UserModelPreference.model_ref.in_(refs)
                ).values(model_ref=AUTO, updated_at=utcnow()))
            await self.db.delete(key)
            await self.db.commit()


def _known(kind: str) -> None:
    if kind not in FIRST_PARTY:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "No such provider")


def view(kind: str, label: str, key: UserModelKey | None) -> dict[str, Any]:
    if key is None:
        return {"provider": kind, "label": label, "connected": False}
    return {"provider": kind, "label": label, "connected": True, "last4": key.key_last4, "status": key.status,
            "validatedAt": key.validated_at.isoformat()}
