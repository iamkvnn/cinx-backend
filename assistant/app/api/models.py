from fastapi import APIRouter, Depends, Response
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.database import get_db
from app.core.problem import ProblemDetailException
from app.models.keys import MAX_KEY_CHARS, KeyService
from app.models.service import AUTO, ModelCatalog
from app.models.vault import Vault
from app.security.auth import RequestUser, current_user


router = APIRouter(prefix="/api/v1/assistant", tags=["assistant-models"])


class KeyBody(BaseModel):
    apiKey: str = Field(min_length=8, max_length=MAX_KEY_CHARS)


def assistant_user(user: RequestUser = Depends(current_user)) -> RequestUser:
    """Anyone who may use the assistant in some persona may pick a model and keep a key."""
    if not any(permission.startswith("assistant.agent.use.") for permission in user.permissions):
        raise ProblemDetailException(403, "FORBIDDEN", "The assistant is not available to this account")
    return user


@router.get("/models")
async def models(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(assistant_user)):
    """What this user may run the assistant on, and their last pick."""
    catalog = ModelCatalog(db)
    items = await catalog.available(user.user_id)
    picked = await catalog.preference(user.user_id) or AUTO
    # a pick that is gone (model switched off, key removed or refused) is not offered as the selection
    selected = picked if any(item["ref"] == picked for item in items) else AUTO
    return {"items": items, "selected": selected, "keysAvailable": Vault().configured}


@router.get("/model-keys")
async def model_keys(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(assistant_user)):
    return await KeyService(db).listing(user.user_id)


@router.put("/model-keys/{provider}")
async def save_model_key(provider: str, body: KeyBody, db: AsyncSession = Depends(get_db),
                         user: RequestUser = Depends(assistant_user)):
    """Store the caller's own key for a provider, after the provider accepted it. The key is never returned."""
    return await KeyService(db).save(user.user_id, provider, body.apiKey)


@router.delete("/model-keys/{provider}", status_code=204)
async def delete_model_key(provider: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(assistant_user)):
    await KeyService(db).delete(user.user_id, provider)
    return Response(status_code=204)
