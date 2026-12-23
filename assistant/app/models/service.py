"""The model catalog: which models exist, which one a turn runs on, and on whose key.

A reference names the choice: `auto` (the tier's model, as before the catalog), `platform:<entry>` (the platform's
key, paid in credits) or `own:<entry>` (the user's own key, no credits).
"""

import logging
import uuid
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

from pydantic_ai.models import Model
from pydantic_ai.settings import ModelSettings
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.billing.credits import TokenWeights
from app.core.problem import ProblemDetailException
from app.llm.gateway import FIRST_PARTY, KINDS, OPENAI_COMPATIBLE, ModelTier, build, entry_settings
from app.models.entities import ModelEntry, ModelProvider, UserModelKey, UserModelPreference
from app.models.vault import Vault, VaultError, last4

log = logging.getLogger(__name__)

AUTO = "auto"
CREDITS, OWN_KEY = "credits", "own_key"
PLATFORM_OWNER = "platform"
THINKING = ("off", "on", "low", "medium", "high")
# the levels a user may pick per message, on a model whose entry thinks at all
EFFORTS = ("low", "medium", "high")
TIERS = tuple(tier.value for tier in ModelTier)


@dataclass(frozen=True)
class Choice:
    """What a reference comes to for this user, before any model is built: enough to decide the credit hold."""

    ref: str
    label: str | None
    billing: str
    # the asked model is gone (switched off, key removed): the turn runs on auto and says so
    fell_back: bool = False

    def view(self) -> dict[str, Any]:
        return {"ref": self.ref, "label": self.label, "source": self.billing, **({"fellBack": True} if self.fell_back else {})}


@dataclass(frozen=True)
class Resolved:
    model: Model
    # None: the caller's own default settings (the configured models, as before the catalog)
    settings: ModelSettings | None
    name: str
    choice: Choice
    weights: TokenWeights | None = None
    context_window: int | None = None
    provider_kind: str | None = None
    key_id: str | None = None

    @property
    def own_key(self) -> bool:
        return self.choice.billing == OWN_KEY


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def parse(ref: str | None) -> tuple[str, str | None]:
    if not ref or ref == AUTO:
        return AUTO, None
    source, _, entry_id = ref.partition(":")
    if source not in ("platform", "own") or not entry_id:
        raise ProblemDetailException(400, "MODEL_UNKNOWN", "That model reference is not valid")
    return source, entry_id


class ModelCatalog:
    def __init__(self, db: AsyncSession, vault: Vault | None = None, http_client=None):
        self.db = db
        self.vault = vault or Vault()
        # tests pass a client on a mock transport; production lets each SDK make its own
        self.http_client = http_client

    # -- what a user may run on -------------------------------------------------------------------------------

    async def _entry(self, entry_id: str) -> tuple[ModelEntry, ModelProvider] | None:
        entry = await self.db.get(ModelEntry, entry_id)
        if entry is None:
            return None
        provider = await self.db.get(ModelProvider, entry.provider_id)
        if provider is None or not provider.enabled:
            return None
        return entry, provider

    async def _key(self, user_id: str, kind: str) -> UserModelKey | None:
        return (await self.db.scalars(
            select(UserModelKey).where(UserModelKey.user_id == user_id, UserModelKey.provider_kind == kind)
        )).one_or_none()

    @staticmethod
    def _platform_ready(entry: ModelEntry, provider: ModelProvider) -> bool:
        return entry.platform_enabled and (provider.kind == OPENAI_COMPATIBLE or bool(provider.key_cipher))

    async def choose(self, user_id: str, ref: str | None) -> Choice:
        """The choice a reference comes to. A model that is gone falls back to auto; a refused key stops the turn."""
        source, entry_id = parse(ref)
        if source == AUTO:
            return Choice(AUTO, None, CREDITS)
        found = await self._entry(entry_id)
        if found is None:
            return Choice(AUTO, None, CREDITS, fell_back=True)
        entry, provider = found
        if source == "platform":
            if not self._platform_ready(entry, provider):
                return Choice(AUTO, None, CREDITS, fell_back=True)
            return Choice(f"platform:{entry.id}", entry.label, CREDITS)
        if not entry.own_key_enabled or provider.kind not in FIRST_PARTY:
            return Choice(AUTO, None, CREDITS, fell_back=True)
        key = await self._key(user_id, provider.kind)
        if key is None:
            return Choice(AUTO, None, CREDITS, fell_back=True)
        if key.status != "VALID":
            raise ProblemDetailException(409, "MODEL_KEY_INVALID", "Your API key was refused by the provider. Replace it, or pick another model.")
        return Choice(f"own:{entry.id}", entry.label, OWN_KEY)

    async def resolve(self, user_id: str, ref: str | None, tier: ModelTier, fallback: Callable[[ModelTier], Model],
                      effort: str | None = None) -> Resolved:
        """The model to call. `fallback` serves auto when no entry is assigned to the tier (the configured models).

        `effort` is the reasoning level the user picked for this message; only an entry that thinks takes it."""
        choice = await self.choose(user_id, ref)
        source, entry_id = parse(choice.ref)
        if source == AUTO:
            assigned = await self._tier_entry(tier)
            if assigned is None:
                model = fallback(tier)
                return Resolved(model, None, getattr(model, "model_name", "unknown"), choice)
            entry, provider = assigned
            return self._built(entry, provider, self._platform_key(provider), choice, effort=effort)
        entry, provider = await self._entry(entry_id)
        if source == "platform":
            return self._built(entry, provider, self._platform_key(provider), choice, effort=effort)
        key = await self._key(user_id, provider.kind)
        if key is None:
            # Removed between choose() and reading the secret.
            return await self.resolve(user_id, AUTO, tier, fallback, effort)
        try:
            secret = self.vault.open(key.key_cipher, user_id, provider.kind)
        except VaultError as exc:
            raise ProblemDetailException(409, "MODEL_KEY_INVALID", "Your stored API key can no longer be read. Add it again.") from exc
        return self._built(entry, provider, secret, choice, key_id=key.id, effort=effort)

    async def _tier_entry(self, tier: ModelTier) -> tuple[ModelEntry, ModelProvider] | None:
        entry = (await self.db.scalars(select(ModelEntry).where(ModelEntry.serves_tier == tier.value))).first()
        if entry is None:
            return None
        provider = await self.db.get(ModelProvider, entry.provider_id)
        if provider is None or not provider.enabled or not self._platform_ready(entry, provider):
            return None
        try:
            self._platform_key(provider)
        except VaultError:
            # a vault key that changed must not take the assistant down: the configured models still answer
            log.error("Provider %s: its stored key does not open; auto falls back to the configured model", provider.id)
            return None
        return entry, provider

    def _platform_key(self, provider: ModelProvider) -> str | None:
        return self.vault.open(provider.key_cipher, PLATFORM_OWNER, provider.id) if provider.key_cipher else None

    @staticmethod
    def thinks(entry: ModelEntry) -> bool:
        """The entry reasons (its thinking is on or a level), so the user may pick how much per message."""
        return entry.thinking in THINKING[1:]

    def _built(self, entry: ModelEntry, provider: ModelProvider, secret: str | None, choice: Choice,
               key_id: str | None = None, effort: str | None = None) -> Resolved:
        thinking = effort if effort in EFFORTS and self.thinks(entry) else entry.thinking
        model = build(provider.kind, entry.model_name, secret, provider.base_url, self.http_client, thinking)
        return Resolved(model, entry_settings(provider.kind, thinking, entry.max_output_tokens), entry.model_name, choice,
                        weights=TokenWeights(entry.input_weight, entry.output_weight), context_window=entry.context_window,
                        provider_kind=provider.kind, key_id=key_id)

    async def available(self, user_id: str) -> list[dict[str, Any]]:
        """Auto, then the platform's models, then the models of each provider the user holds a working key for."""
        rows = (await self.db.execute(
            select(ModelEntry, ModelProvider).join(ModelProvider, ModelProvider.id == ModelEntry.provider_id)
            .where(ModelProvider.enabled.is_(True)).order_by(ModelProvider.label, ModelEntry.label)
        )).all()
        keys = {key.provider_kind for key in (await self.db.scalars(
            select(UserModelKey).where(UserModelKey.user_id == user_id, UserModelKey.status == "VALID"))).all()}
        items: list[dict[str, Any]] = [{"ref": AUTO, "label": None, "provider": None, "source": CREDITS}]
        for entry, provider in rows:
            if self._platform_ready(entry, provider):
                items.append({"ref": f"platform:{entry.id}", "label": entry.label, "provider": provider.kind, "source": CREDITS,
                              "weights": {"input": entry.input_weight, "output": entry.output_weight}, **self._efforts(entry)})
        for entry, provider in rows:
            if entry.own_key_enabled and provider.kind in keys:
                items.append({"ref": f"own:{entry.id}", "label": entry.label, "provider": provider.kind, "source": OWN_KEY, **self._efforts(entry)})
        return items

    def _efforts(self, entry: ModelEntry) -> dict[str, Any]:
        """The levels the picker offers on this model and the one it runs at when the user picks none."""
        if not self.thinks(entry):
            return {}
        return {"efforts": list(EFFORTS), "effort": entry.thinking if entry.thinking in EFFORTS else "medium"}

    # -- the user's last pick ---------------------------------------------------------------------------------

    async def preference(self, user_id: str) -> str | None:
        row = await self.db.get(UserModelPreference, user_id)
        return row.model_ref if row else None

    async def remember(self, user_id: str, ref: str) -> None:
        row = await self.db.get(UserModelPreference, user_id)
        if row is None:
            self.db.add(UserModelPreference(user_id=user_id, model_ref=ref, updated_at=utcnow()))
        else:
            row.model_ref, row.updated_at = ref, utcnow()

    async def refused(self, key_id: str | None) -> None:
        """The provider refused the user's key during a turn: it stays stored, marked for replacement."""
        key = await self.db.get(UserModelKey, key_id) if key_id else None
        if key is not None:
            key.status = "INVALID"
            await self.db.commit()

    # -- admin ------------------------------------------------------------------------------------------------

    async def providers(self) -> list[ModelProvider]:
        return list((await self.db.scalars(select(ModelProvider).order_by(ModelProvider.label))).all())

    async def entries(self) -> list[ModelEntry]:
        return list((await self.db.scalars(select(ModelEntry).order_by(ModelEntry.label))).all())

    async def save_provider(self, by: str, provider_id: str | None, *, kind: str | None = None, label: str | None = None,
                            base_url: str | None = None, api_key: str | None = None, enabled: bool | None = None) -> ModelProvider:
        if provider_id is None:
            if kind not in KINDS:
                raise ProblemDetailException(422, "VALIDATION_FAILED", "Unknown provider kind")
            if kind in FIRST_PARTY and (await self.db.scalars(select(ModelProvider).where(ModelProvider.kind == kind))).first():
                raise ProblemDetailException(409, "CONFLICT", "That provider already exists")
            provider = ModelProvider(id=str(uuid.uuid4()), kind=kind, label=label or kind, enabled=True, updated_at=utcnow())
            self.db.add(provider)
        else:
            provider = await self.db.get(ModelProvider, provider_id)
            if provider is None:
                raise ProblemDetailException(404, "NOT_FOUND", "No such provider")
        if label:
            provider.label = label
        if provider.kind == OPENAI_COMPATIBLE:
            if base_url:
                provider.base_url = base_url.rstrip("/")
            if not provider.base_url:
                raise ProblemDetailException(422, "VALIDATION_FAILED", "An OpenAI-compatible server needs its address")
        if api_key:
            provider.key_cipher = self.vault.seal(api_key, PLATFORM_OWNER, provider.id)
            provider.key_last4 = last4(api_key)
        if enabled is not None:
            if not enabled and await self._serving(provider_id=provider.id):
                raise ProblemDetailException(409, "MODEL_SERVES_TIER", "A model of this provider serves auto; reassign that tier first")
            provider.enabled = enabled
        provider.updated_by, provider.updated_at = by, utcnow()
        await self.db.commit()
        return provider

    async def delete_provider(self, provider_id: str) -> None:
        provider = await self.db.get(ModelProvider, provider_id)
        if provider is None:
            return
        if await self._serving(provider_id=provider_id):
            raise ProblemDetailException(409, "MODEL_SERVES_TIER", "A model of this provider serves auto; reassign that tier first")
        for entry in (await self.db.scalars(select(ModelEntry).where(ModelEntry.provider_id == provider_id))).all():
            await self.db.delete(entry)
        await self.db.delete(provider)
        await self.db.commit()

    async def save_entry(self, by: str, entry_id: str | None, fields: dict[str, Any]) -> ModelEntry:
        if entry_id is None:
            provider = await self.db.get(ModelProvider, fields.get("provider_id") or "")
            if provider is None:
                raise ProblemDetailException(422, "VALIDATION_FAILED", "Unknown provider")
            taken = (await self.db.scalars(select(ModelEntry).where(
                ModelEntry.provider_id == provider.id, ModelEntry.model_name == fields["model_name"]))).first()
            if taken is not None:
                raise ProblemDetailException(409, "CONFLICT", "That model is already listed for this provider")
            entry = ModelEntry(id=str(uuid.uuid4()), provider_id=provider.id, model_name=fields["model_name"],
                               label=fields.get("label") or fields["model_name"], input_weight=1.0, output_weight=4.0,
                               platform_enabled=False, own_key_enabled=False, updated_at=utcnow())
            self.db.add(entry)
        else:
            entry = await self.db.get(ModelEntry, entry_id)
            if entry is None:
                raise ProblemDetailException(404, "NOT_FOUND", "No such model")
            provider = await self.db.get(ModelProvider, entry.provider_id)
        if fields.get("thinking") not in (None, *THINKING):
            raise ProblemDetailException(422, "VALIDATION_FAILED", "Unknown thinking setting")
        tier = fields.get("serves_tier", entry.serves_tier)
        if tier not in (None, *TIERS):
            raise ProblemDetailException(422, "VALIDATION_FAILED", "Unknown tier")
        for name in ("label", "thinking", "input_weight", "output_weight", "context_window", "max_output_tokens",
                     "platform_enabled", "own_key_enabled"):
            # a named null clears a setting that may be empty; the others keep their value
            if name in fields and (fields[name] is not None or name in ("thinking", "context_window", "max_output_tokens")):
                setattr(entry, name, fields[name])
        if entry.own_key_enabled and provider.kind not in FIRST_PARTY:
            raise ProblemDetailException(422, "VALIDATION_FAILED", "Only Anthropic, OpenAI and Google models can run on a user's key")
        if tier and not entry.platform_enabled:
            raise ProblemDetailException(409, "MODEL_SERVES_TIER", "A model that serves auto must stay on for the platform")
        if tier != entry.serves_tier:
            if tier:
                # one entry per tier: taking it over releases whoever had it
                for other in (await self.db.scalars(select(ModelEntry).where(ModelEntry.serves_tier == tier))).all():
                    other.serves_tier = None
            entry.serves_tier = tier
        entry.updated_by, entry.updated_at = by, utcnow()
        await self.db.commit()
        return entry

    async def delete_entry(self, entry_id: str) -> None:
        entry = await self.db.get(ModelEntry, entry_id)
        if entry is None:
            return
        if entry.serves_tier:
            raise ProblemDetailException(409, "MODEL_SERVES_TIER", "This model serves auto; reassign that tier first")
        await self.db.delete(entry)
        await self.db.commit()

    async def _serving(self, provider_id: str) -> bool:
        return (await self.db.scalars(select(ModelEntry).where(
            ModelEntry.provider_id == provider_id, ModelEntry.serves_tier.is_not(None)))).first() is not None

    async def for_probe(self, entry_id: str) -> Resolved:
        """The entry on the platform's key, whether or not it is switched on yet: what "test the connection" calls."""
        entry = await self.db.get(ModelEntry, entry_id)
        provider = await self.db.get(ModelProvider, entry.provider_id) if entry else None
        if entry is None or provider is None:
            raise ProblemDetailException(404, "NOT_FOUND", "No such model")
        if provider.kind in FIRST_PARTY and not provider.key_cipher:
            raise ProblemDetailException(409, "MODEL_PROVIDER_KEY_MISSING", "Enter the provider's API key first")
        return self._built(entry, provider, self._platform_key(provider), Choice(f"platform:{entry.id}", entry.label, CREDITS))
