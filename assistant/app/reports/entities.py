from datetime import datetime

from sqlalchemy import DateTime, Index, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base


class AnswerReport(Base):
    """A learner's report that an assistant answer was wrong, with a copy of the turn: deleting the chat keeps it."""

    __tablename__ = "answer_report"
    __table_args__ = (
        UniqueConstraint("turn_id", "user_id", name="uq_answer_report_turn_user"),
        Index("ix_answer_report_status_created", "status", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    # no foreign key: a learner who deletes the session deletes its turns, and the report must stay
    turn_id: Mapped[str] = mapped_column(String(36))
    session_id: Mapped[str] = mapped_column(String(36))
    user_id: Mapped[str] = mapped_column(String(64))
    capability_id: Mapped[str | None] = mapped_column(String(80), nullable=True)
    mode: Mapped[str | None] = mapped_column(String(30), nullable=True)
    course_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    lesson_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    reason: Mapped[str] = mapped_column(String(30))
    note: Mapped[str | None] = mapped_column(Text, nullable=True)
    user_message: Mapped[str] = mapped_column(Text)
    answer: Mapped[str] = mapped_column(Text)
    model: Mapped[str | None] = mapped_column(String(120), nullable=True)
    # OPEN, REVIEWED or DISMISSED
    status: Mapped[str] = mapped_column(String(20))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    reviewed_by: Mapped[str | None] = mapped_column(String(64), nullable=True)
    reviewed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
