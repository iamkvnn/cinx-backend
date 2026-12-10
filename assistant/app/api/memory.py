from fastapi import APIRouter, Depends, Response
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.database import get_db
from app.memory.entities import LearnerMemory
from app.memory.service import MAX_TEXT, MemoryKind, MemoryService
from app.security.auth import RequestUser, current_user, require_permission


router = APIRouter(prefix="/api/v1/assistant", tags=["assistant-memory"])

USE_LEARNER = "assistant.agent.use.learner"


class MemoryEdit(BaseModel):
    text: str | None = Field(default=None, min_length=1, max_length=MAX_TEXT)
    kind: MemoryKind | None = None


def _learner(user: RequestUser = Depends(current_user)) -> RequestUser:
    require_permission(user, USE_LEARNER)
    return user


@router.get("/memory-consent")
async def get_consent(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    consent = await MemoryService(db).consented(user.user_id)
    return {"granted": consent}


@router.put("/memory-consent")
async def grant_consent(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    consent = await MemoryService(db).grant(user.user_id)
    return {"granted": True, "grantedAt": consent.granted_at.isoformat()}


@router.delete("/memory-consent")
async def revoke_consent(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    """Withdrawing consent deletes every memory at once."""
    deleted = await MemoryService(db).revoke(user.user_id)
    return {"granted": False, "deleted": deleted}


@router.get("/memories")
async def list_memories(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    return {"items": [_view(m) for m in await MemoryService(db).list(user.user_id)]}


@router.patch("/memories/{memory_id}")
async def edit_memory(memory_id: str, request: MemoryEdit, db: AsyncSession = Depends(get_db),
                      user: RequestUser = Depends(_learner)):
    return _view(await MemoryService(db).edit(memory_id, user.user_id, request.text, request.kind))


@router.delete("/memories/{memory_id}", status_code=204)
async def delete_memory(memory_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    await MemoryService(db).remove(memory_id, user.user_id)
    return Response(status_code=204)


@router.delete("/memories")
async def delete_all_memories(db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_learner)):
    return {"deleted": await MemoryService(db).remove_all(user.user_id)}


def _view(memory: LearnerMemory) -> dict:
    return {
        "id": memory.id,
        "kind": memory.kind,
        "text": memory.text,
        "createdAt": memory.created_at.isoformat(),
        "updatedAt": memory.updated_at.isoformat(),
        "lastUsedAt": memory.last_used_at.isoformat(),
    }
