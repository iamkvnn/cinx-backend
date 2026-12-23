from datetime import datetime

from sqlalchemy import Boolean, DateTime, ForeignKey, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base, JsonDoc


class LessonDraft(Base):
    """CozX's script of scenes for one VIDEO or ARTICLE lesson, edited by its authors and by CozX.

    Assistant's own data, not the lesson: learning receives only what an author exports and attaches (BR-AIC-01).
    One per lesson (BR-AIC-15); kept until an author deletes it or the lesson goes (BR-AIC-21).
    """

    __tablename__ = "lesson_draft"
    __table_args__ = (UniqueConstraint("lesson_id", name="uq_lesson_draft_lesson"),
                      Index("ix_lesson_draft_course", "course_id"))

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    course_id: Mapped[str] = mapped_column(String(64))
    lesson_id: Mapped[str] = mapped_column(String(64))
    # VIDEO or ARTICLE
    lesson_type: Mapped[str] = mapped_column(String(10))
    # who asked for it, and whose credits paid for the first draft (the course owner, BR-AIC-05)
    created_by: Mapped[str] = mapped_column(String(64))
    owner_id: Mapped[str] = mapped_column(String(64))
    brief: Mapped[str] = mapped_column(Text)
    language: Mapped[str] = mapped_column(String(10))
    target_minutes: Mapped[int] = mapped_column(Integer)
    voice: Mapped[str | None] = mapped_column(String(40), nullable=True)
    # the lesson's own layout set (BR-AIS-29), one layoutSet of the style spec; None uses the course's
    layout_set: Mapped[dict | None] = mapped_column(JsonDoc, nullable=True)
    # what the background job needs of the course's layout set to pick a slot per scene, read with the user's token when
    # the draft is started (the job has none): per kind, each variant's id, name, useWhen and illustration flag
    layout_hints: Mapped[dict | None] = mapped_column(JsonDoc, nullable=True)
    # DRAFTING (the first draft is being written), OPEN, or FAILED (the first draft could not be written)
    status: Mapped[str] = mapped_column(String(10))
    run_id: Mapped[str | None] = mapped_column(String(36))
    dispatch_pending: Mapped[bool] = mapped_column(Boolean, default=False)
    error: Mapped[str | None] = mapped_column(String(60), nullable=True)
    reason: Mapped[str | None] = mapped_column(Text, nullable=True)
    # list of Scene (app/lesson_drafts/schemas.py), in order
    scenes: Mapped[list] = mapped_column(JsonDoc, default=list)
    version: Mapped[int] = mapped_column(Integer, default=1)
    model: Mapped[str | None] = mapped_column(String(120), nullable=True)
    # the model the instructor's conversation ran on when the draft was started: the job writes on the same one
    model_ref: Mapped[str | None] = mapped_column(String(60), nullable=True)
    credits: Mapped[int] = mapped_column(Integer, default=0)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class LessonDraftFailure(Base):
    """Failure history is independent of editable scene revisions."""

    __tablename__ = "lesson_draft_failure"
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    draft_id: Mapped[str] = mapped_column(ForeignKey("lesson_draft.id", ondelete="CASCADE"), index=True)
    scene_number: Mapped[int | None] = mapped_column(Integer)
    error: Mapped[str] = mapped_column(String(60))
    reason: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class LessonDraftRevision(Base):
    """The scenes as they were before a change, so an author can see or restore what CozX or a co-author replaced."""

    __tablename__ = "lesson_draft_revision"
    __table_args__ = (Index("ix_lesson_draft_revision_draft", "draft_id", "version"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    draft_id: Mapped[str] = mapped_column(String(36), ForeignKey("lesson_draft.id", ondelete="CASCADE"))
    version: Mapped[int] = mapped_column(Integer)
    scenes: Mapped[list] = mapped_column(JsonDoc)
    # instructor or agent: who made the change that replaced these scenes
    actor: Mapped[str] = mapped_column(String(10))
    actor_id: Mapped[str] = mapped_column(String(64))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
