from datetime import datetime

from sqlalchemy import Boolean, DateTime, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base, JsonDoc


class AiSuggestion(Base):
    """One background suggestion made from one domain event; a person on the business screen decides what happens."""

    __tablename__ = "ai_suggestion"
    __table_args__ = (
        UniqueConstraint("kind", "source_event_id", name="uq_suggestion_kind_event"),
        Index("ix_ai_suggestion_subject", "kind", "subject_id"),
        Index("ix_ai_suggestion_owner_day", "owner_user_id", "kind", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    # COURSE_CHECK, QNA_DRAFT or GRADING
    kind: Mapped[str] = mapped_column(String(30))
    # COURSE, QUESTION or SUBMISSION, with the id the business screen knows it by
    subject_type: Mapped[str] = mapped_column(String(30))
    subject_id: Mapped[str] = mapped_column(String(64))
    course_id: Mapped[str] = mapped_column(String(64))
    # the scope of the kind's switch when it is not the course (the assignment of a submission)
    scope_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # whose plan quota pays, the course owner; known once the kind has read its inputs
    owner_user_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # who caused the event (the asker of a question), for the per-person anti-spam limit
    actor_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # PENDING, READY, FAILED or SKIPPED (skip_reason says why: quota, switch, disabled, spam, budget)
    status: Mapped[str] = mapped_column(String(20))
    skip_reason: Mapped[str | None] = mapped_column(String(40), nullable=True)
    payload: Mapped[dict | None] = mapped_column(JsonDoc, nullable=True)
    model: Mapped[str | None] = mapped_column(String(120), nullable=True)
    # weighted-token cost, kept for budgets and evals; the plan quota is charged one unit
    credits: Mapped[int] = mapped_column(Integer, default=0)
    # ACCEPTED, EDITED or DISMISSED, set by the person who acted on it
    outcome: Mapped[str | None] = mapped_column(String(20), nullable=True)
    outcome_by: Mapped[str | None] = mapped_column(String(64), nullable=True)
    error: Mapped[str | None] = mapped_column(Text, nullable=True)
    source_event_id: Mapped[str] = mapped_column(String(64))
    input_hash: Mapped[str | None] = mapped_column(String(64), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class AiAutomationSetting(Base):
    """A switch for one kind of background suggestion on one course or assignment; a missing row means the default."""

    __tablename__ = "ai_automation_setting"

    # COURSE or ASSIGNMENT
    scope_type: Mapped[str] = mapped_column(String(20), primary_key=True)
    scope_id: Mapped[str] = mapped_column(String(64), primary_key=True)
    kind: Mapped[str] = mapped_column(String(30), primary_key=True)
    enabled: Mapped[bool] = mapped_column(Boolean)
    updated_by: Mapped[str] = mapped_column(String(64))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
