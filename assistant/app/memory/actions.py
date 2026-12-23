"""memory.save: the assistant proposes remembering something; it is stored only once the learner approves."""

from typing import Any

from pydantic import BaseModel, Field, field_validator

from app.actions.entities import PendingAction
from app.actions.types import ActionType, ApproverRule, action_types, change
from app.core import database
from app.core.problem import ProblemDetailException
from app.memory.service import MAX_TEXT, MemoryKind, MemoryService, check_text
from app.tools.http import ServiceClient, ToolHttpError


MEMORY_SAVE = "memory.save"


class MemorySave(BaseModel):
    kind: MemoryKind
    text: str = Field(min_length=1, max_length=MAX_TEXT)

    @field_validator("text")
    @classmethod
    def _plain(cls, value: str) -> str:
        try:
            return check_text(value)
        except ProblemDetailException as exc:
            raise ValueError(exc.detail) from exc


def _preview(payload: MemorySave) -> dict[str, Any]:
    return {"kind": payload.kind.value, "text": payload.text}


async def _save(payload: MemorySave, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    # the key is assistant-action:{id}:v{n}; the owner comes from the action, never from the editable payload
    action_id = idempotency_key.split(":")[1]
    async with database.SessionLocal() as db:
        action = await db.get(PendingAction, action_id)
        if action is None:
            raise ToolHttpError(404, "RESOURCE_NOT_FOUND", "The memory proposal is gone", False)
        try:
            memory = await MemoryService(db).save_approved(action.actor_user_id, payload.kind, payload.text, action_id, action.created_at)
        except ProblemDetailException as exc:
            raise ToolHttpError(exc.status, exc.code, exc.detail, False) from exc
        return {"memoryId": memory.id, "kind": memory.kind, "text": memory.text}


action_types.register(
    ActionType(
        id=MEMORY_SAVE,
        target_service="assistant",
        payload_model=MemorySave,
        approver_rule=ApproverRule.SELF,
        preview=_preview,
        execute=_save,
        changes=lambda payload, result: [change("memory", result.get("memoryId"), "created")],
    )
)
