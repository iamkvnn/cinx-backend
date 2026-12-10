"""Learners report wrong answers; admins review them. A report copies the turn, so it outlives the conversation."""

import uuid
from datetime import datetime, timedelta, timezone

from sqlalchemy import delete, func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.metrics import ANSWER_REPORTS
from app.core.problem import ProblemDetailException
from app.reports.entities import AnswerReport
from app.security.auth import RequestUser
from app.sessions.entities import AgentSession, AgentTurn


RETENTION = timedelta(days=365)
REASONS = ("WRONG_CONTENT", "WRONG_CITATION", "NOT_WHAT_I_ASKED", "OTHER")
REVIEW_STATUSES = ("REVIEWED", "DISMISSED")


def now() -> datetime:
    return datetime.now(timezone.utc)


class AnswerReportService:
    def __init__(self, db: AsyncSession):
        self.db = db

    async def report(self, user: RequestUser, turn_id: str, reason: str, note: str | None) -> AnswerReport:
        """One report per answer and learner; reporting again replaces the reason and note and reopens it."""
        turn = await self.db.get(AgentTurn, turn_id)
        session = await self.db.get(AgentSession, turn.session_id) if turn else None
        # someone else's answer reads as missing, so a turn id cannot be probed
        if turn is None or session is None or session.user_id != user.user_id or turn.status != "COMPLETED":
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Answer not found")
        report = (
            await self.db.scalars(select(AnswerReport).where(AnswerReport.turn_id == turn_id,
                                                              AnswerReport.user_id == user.user_id))
        ).one_or_none()
        at = now()
        first = report is None
        if first:
            context = turn.context or {}
            report = AnswerReport(
                id=str(uuid.uuid4()), turn_id=turn.id, session_id=session.id, user_id=user.user_id,
                capability_id=turn.capability_id, mode=turn.mode, course_id=context.get("courseId"),
                lesson_id=context.get("lessonId"), user_message=turn.user_message, answer=turn.answer or "",
                model=turn.model, created_at=at,
            )
            self.db.add(report)
        report.reason, report.note, report.status, report.updated_at = reason, note, "OPEN", at
        report.reviewed_by = report.reviewed_at = None
        try:
            await self.db.commit()
        except IntegrityError as exc:
            await self.db.rollback()
            raise ProblemDetailException(409, "CONFLICT", "This answer is being reported already", retryable=True) from exc
        if first:
            ANSWER_REPORTS.labels(turn.capability_id or "none", reason).inc()
        return report

    async def list(self, status: str | None, page: int, size: int) -> tuple[list[AnswerReport], int]:
        query = select(AnswerReport)
        counted = select(func.count()).select_from(AnswerReport)
        if status:
            query = query.where(AnswerReport.status == status)
            counted = counted.where(AnswerReport.status == status)
        rows = await self.db.scalars(query.order_by(AnswerReport.created_at.desc()).offset((page - 1) * size).limit(size))
        return list(rows.all()), (await self.db.scalar(counted)) or 0

    async def review(self, report_id: str, status: str, reviewer: RequestUser) -> AnswerReport:
        report = await self.db.get(AnswerReport, report_id)
        if report is None:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Report not found")
        at = now()
        report.status, report.reviewed_by, report.reviewed_at, report.updated_at = status, reviewer.user_id, at, at
        await self.db.commit()
        return report

    async def purge_stale(self, at: datetime | None = None) -> int:
        """A report and its copy of the conversation are kept for twelve months."""
        cutoff = (at or now()) - RETENTION
        deleted = (await self.db.execute(delete(AnswerReport).where(AnswerReport.created_at < cutoff))).rowcount
        await self.db.commit()
        return deleted or 0
