from typing import Any, Literal

from fastapi import APIRouter, Depends, Path, Query
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.governance import MANAGE_CAPABILITIES
from app.core.database import get_db
from app.reports.entities import AnswerReport
from app.reports.service import AnswerReportService
from app.security.auth import RequestUser, current_user, require_permission


router = APIRouter(prefix="/api/v1/assistant", tags=["assistant-reports"])


class AnswerReportRequest(BaseModel):
    reason: Literal["WRONG_CONTENT", "WRONG_CITATION", "NOT_WHAT_I_ASKED", "OTHER"]
    note: str | None = Field(default=None, max_length=500)


class ReportReview(BaseModel):
    status: Literal["REVIEWED", "DISMISSED"]


@router.post("/turns/{turn_id}/report")
async def report_answer(
    request: AnswerReportRequest,
    turn_id: str = Path(max_length=36),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    note = (request.note or "").strip() or None
    report = await AnswerReportService(db).report(user, turn_id, request.reason, note)
    return {"id": report.id, "turnId": report.turn_id, "reason": report.reason, "note": report.note,
            "createdAt": report.created_at.isoformat(), "updatedAt": report.updated_at.isoformat()}


@router.get("/admin/answer-reports")
async def list_answer_reports(
    status: Literal["OPEN", "REVIEWED", "DISMISSED"] | None = None,
    page: int = Query(default=1, ge=1),
    size: int = Query(default=20, ge=1, le=100),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    require_permission(user, MANAGE_CAPABILITIES)
    items, total = await AnswerReportService(db).list(status, page, size)
    return {"items": [_admin_view(report) for report in items], "page": page, "size": size, "total": total}


@router.patch("/admin/answer-reports/{report_id}")
async def review_answer_report(
    request: ReportReview,
    report_id: str = Path(max_length=36),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    require_permission(user, MANAGE_CAPABILITIES)
    return _admin_view(await AnswerReportService(db).review(report_id, request.status, user))


def _admin_view(report: AnswerReport) -> dict[str, Any]:
    return {
        "id": report.id, "turnId": report.turn_id, "userId": report.user_id, "capabilityId": report.capability_id,
        "mode": report.mode, "courseId": report.course_id, "lessonId": report.lesson_id, "reason": report.reason,
        "note": report.note, "userMessage": report.user_message, "answer": report.answer, "model": report.model,
        "status": report.status, "createdAt": report.created_at.isoformat(), "updatedAt": report.updated_at.isoformat(),
        "reviewedBy": report.reviewed_by,
        "reviewedAt": report.reviewed_at.isoformat() if report.reviewed_at else None,
    }
