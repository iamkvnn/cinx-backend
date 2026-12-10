from typing import Literal

from fastapi import APIRouter, Depends, Path
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.instructor import USE_INSTRUCTOR
from app.core.database import get_db
from app.lab_drafts.entities import LabDraft
from app.lab_drafts.service import MAX_PROMPT_CHARS, LabDraftService
from app.lab_drafts.workflow import start_lab_draft
from app.security.auth import RequestUser, current_user, require_permission
from app.tools.http import service_client


router = APIRouter(prefix="/api/v1/assistant/lab-drafts", tags=["assistant-lab-drafts"])


def _instructor(user: RequestUser = Depends(current_user)) -> RequestUser:
    require_permission(user, USE_INSTRUCTOR)
    return user


class LabDraftRequest(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    lessonId: str = Field(min_length=1, max_length=64)
    prompt: str = Field(min_length=1, max_length=MAX_PROMPT_CHARS)
    runtimeId: Literal["python-3.12", "node-22-js", "node-22-ts", "java-21", "cpp-gcc14", "postgres-16"]
    mode: Literal["FUNCTION", "PROGRAM"] = "FUNCTION"


@router.post("", status_code=202)
async def create_lab_draft(request: LabDraftRequest, db: AsyncSession = Depends(get_db),
                           user: RequestUser = Depends(_instructor)):
    """Queues the draft; poll GET until it is PASSED or FAILED. Nothing is written to the lab."""
    draft = await LabDraftService(db, service_client).create(user, request.courseId, request.lessonId, request.prompt,
                                                             request.runtimeId, request.mode)
    await start_lab_draft(draft.id)
    return _view(draft)


@router.get("/{draft_id}")
async def get_lab_draft(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                        user: RequestUser = Depends(_instructor)):
    return _view(await LabDraftService(db, service_client).get(user, draft_id))


def _view(draft: LabDraft) -> dict:
    """The web's LabAiDraft, plus the ids it was asked for and, when FAILED, why. The proposal is empty until PASSED."""
    proposal = draft.payload or {}
    return {
        "id": draft.id, "status": draft.status, "mode": draft.mode, "runtimeId": draft.runtime_id,
        "signature": proposal.get("signature"), "statement": proposal.get("statement", ""),
        "solutionCode": proposal.get("solutionCode", ""), "cases": proposal.get("cases", []),
        "hints": proposal.get("hints", []), "courseId": draft.course_id, "lessonId": draft.lesson_id,
        "error": draft.error, "reason": draft.reason, "createdAt": draft.created_at.isoformat(),
    }
