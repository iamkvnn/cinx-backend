from datetime import datetime

from sqlalchemy import DateTime, Index, Integer, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base, JsonDoc


class LabDraft(Base):
    """CozX's proposal for one coding lab. Only a proposal: the Studio writes it to learning when the author applies it."""

    __tablename__ = "lab_draft"
    __table_args__ = (Index("ix_lab_draft_user", "user_id", "created_at"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    user_id: Mapped[str] = mapped_column(String(64))
    course_id: Mapped[str] = mapped_column(String(64))
    lesson_id: Mapped[str] = mapped_column(String(64))
    prompt: Mapped[str] = mapped_column(Text)
    runtime_id: Mapped[str] = mapped_column(String(30))
    # FUNCTION or PROGRAM
    mode: Mapped[str] = mapped_column(String(10))
    # QUEUED, RUNNING, PASSED (a proposal that passed validation) or FAILED
    status: Mapped[str] = mapped_column(String(10))
    # a code from a fixed set: VALIDATION_FAILED, QUOTA_EXCEEDED, CAPABILITY_DISABLED, TIMEOUT or the exception's name
    error: Mapped[str | None] = mapped_column(String(60), nullable=True)
    # what the validation found wrong, or the problem's detail
    reason: Mapped[str | None] = mapped_column(Text, nullable=True)
    # signature, statement, solutionCode, cases, hints; set when PASSED
    payload: Mapped[dict | None] = mapped_column(JsonDoc, nullable=True)
    model: Mapped[str | None] = mapped_column(String(120), nullable=True)
    credits: Mapped[int] = mapped_column(Integer, default=0)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
