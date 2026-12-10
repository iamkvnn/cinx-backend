from typing import Literal

from fastapi import APIRouter, Depends, Response
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.database import get_db
from app.core.problem import ProblemDetailException
from app.llm.gateway import OPENAI_COMPATIBLE
from app.models.entities import ModelEntry, ModelProvider
from app.models.keys import MAX_KEY_CHARS
from app.models.probe import probe_model, refuse_private
from app.models.service import ModelCatalog
from app.security.auth import RequestUser, current_user, require_permission


router = APIRouter(prefix="/api/v1/assistant/admin", tags=["assistant-models-admin"])

# the catalog decides which models every turn runs on: the same right as the capability kill switch
MANAGE = "assistant.capability.manage.any"

Kind = Literal["anthropic", "openai", "google", "openai_compatible"]
Thinking = Literal["off", "on", "low", "medium", "high"]
Tier = Literal["default", "fast"]


class ProviderCreate(BaseModel):
    kind: Kind
    label: str = Field(min_length=1, max_length=80)
    baseUrl: str | None = Field(default=None, max_length=300)
    apiKey: str | None = Field(default=None, min_length=8, max_length=MAX_KEY_CHARS)


class ProviderUpdate(BaseModel):
    label: str | None = Field(default=None, min_length=1, max_length=80)
    baseUrl: str | None = Field(default=None, max_length=300)
    apiKey: str | None = Field(default=None, min_length=8, max_length=MAX_KEY_CHARS)
    enabled: bool | None = None


class EntryFields(BaseModel):
    label: str | None = Field(default=None, min_length=1, max_length=80)
    thinking: Thinking | None = None
    inputWeight: float | None = Field(default=None, gt=0, le=1000)
    outputWeight: float | None = Field(default=None, gt=0, le=1000)
    contextWindow: int | None = Field(default=None, ge=1000, le=10_000_000)
    maxOutputTokens: int | None = Field(default=None, ge=256, le=1_000_000)
    platformEnabled: bool | None = None
    ownKeyEnabled: bool | None = None
    servesTier: Tier | None = None

    def fields(self) -> dict:
        """Only what the request named, under the entity's names; an explicit null clears a nullable setting."""
        names = {"label": "label", "thinking": "thinking", "inputWeight": "input_weight", "outputWeight": "output_weight",
                 "contextWindow": "context_window", "maxOutputTokens": "max_output_tokens",
                 "platformEnabled": "platform_enabled", "ownKeyEnabled": "own_key_enabled", "servesTier": "serves_tier"}
        return {names[name]: getattr(self, name) for name in self.model_fields_set if name in names}


class EntryCreate(EntryFields):
    providerId: str = Field(min_length=1, max_length=36)
    modelName: str = Field(min_length=1, max_length=120)


def admin(user: RequestUser = Depends(current_user)) -> RequestUser:
    require_permission(user, MANAGE)
    return user


def writer(user: RequestUser = Depends(admin)) -> RequestUser:
    if not user.mfa:
        raise ProblemDetailException(403, "MFA_STEP_UP_REQUIRED", "Confirm with multi-factor authentication first")
    return user


def provider_view(row: ModelProvider) -> dict:
    return {"id": row.id, "kind": row.kind, "label": row.label, "baseUrl": row.base_url, "hasKey": bool(row.key_cipher),
            "keyLast4": row.key_last4, "enabled": row.enabled, "updatedAt": row.updated_at.isoformat()}


def entry_view(row: ModelEntry) -> dict:
    return {"id": row.id, "providerId": row.provider_id, "modelName": row.model_name, "label": row.label,
            "thinking": row.thinking, "inputWeight": row.input_weight, "outputWeight": row.output_weight,
            "contextWindow": row.context_window, "maxOutputTokens": row.max_output_tokens,
            "platformEnabled": row.platform_enabled, "ownKeyEnabled": row.own_key_enabled, "servesTier": row.serves_tier,
            "updatedAt": row.updated_at.isoformat()}


@router.get("/model-providers")
async def providers(db: AsyncSession = Depends(get_db), _: RequestUser = Depends(admin)):
    return {"items": [provider_view(row) for row in await ModelCatalog(db).providers()]}


@router.post("/model-providers", status_code=201)
async def create_provider(body: ProviderCreate, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(writer)):
    if body.kind == OPENAI_COMPATIBLE:
        refuse_private(body.baseUrl or "")
    row = await ModelCatalog(db).save_provider(user.user_id, None, kind=body.kind, label=body.label,
                                               base_url=body.baseUrl, api_key=body.apiKey)
    return provider_view(row)


@router.put("/model-providers/{provider_id}")
async def update_provider(provider_id: str, body: ProviderUpdate, db: AsyncSession = Depends(get_db),
                          user: RequestUser = Depends(writer)):
    if body.baseUrl:
        refuse_private(body.baseUrl)
    row = await ModelCatalog(db).save_provider(user.user_id, provider_id, label=body.label, base_url=body.baseUrl,
                                               api_key=body.apiKey, enabled=body.enabled)
    return provider_view(row)


@router.delete("/model-providers/{provider_id}", status_code=204)
async def delete_provider(provider_id: str, db: AsyncSession = Depends(get_db), _: RequestUser = Depends(writer)):
    await ModelCatalog(db).delete_provider(provider_id)
    return Response(status_code=204)


@router.get("/models")
async def entries(db: AsyncSession = Depends(get_db), _: RequestUser = Depends(admin)):
    return {"items": [entry_view(row) for row in await ModelCatalog(db).entries()]}


@router.post("/models", status_code=201)
async def create_entry(body: EntryCreate, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(writer)):
    fields = {**body.fields(), "provider_id": body.providerId, "model_name": body.modelName}
    return entry_view(await ModelCatalog(db).save_entry(user.user_id, None, fields))


@router.put("/models/{entry_id}")
async def update_entry(entry_id: str, body: EntryFields, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(writer)):
    return entry_view(await ModelCatalog(db).save_entry(user.user_id, entry_id, body.fields()))


@router.delete("/models/{entry_id}", status_code=204)
async def delete_entry(entry_id: str, db: AsyncSession = Depends(get_db), _: RequestUser = Depends(writer)):
    await ModelCatalog(db).delete_entry(entry_id)
    return Response(status_code=204)


@router.post("/models/{entry_id}/probe")
async def probe(entry_id: str, db: AsyncSession = Depends(get_db), _: RequestUser = Depends(writer)):
    """One short tool-calling run on the platform's key: says whether the model can serve the assistant."""
    return await probe_model(await ModelCatalog(db).for_probe(entry_id))
