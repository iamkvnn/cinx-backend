"""Drafting many lessons at once: one job row per request, one lesson draft per lesson.

Revision ID: 0017_lesson_draft_job
Revises: 0016_lesson_draft
"""

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql


revision = "0017_lesson_draft_job"
down_revision = "0016_lesson_draft"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "lesson_draft_job",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("course_id", sa.String(64), nullable=False),
        sa.Column("created_by", sa.String(64), nullable=False),
        sa.Column("owner_id", sa.String(64), nullable=False),
        sa.Column("lesson_ids", postgresql.JSONB, nullable=False, server_default="[]"),
        sa.Column("lessons", postgresql.JSONB, nullable=False, server_default="{}"),
        sa.Column("language", sa.String(10), nullable=False),
        sa.Column("target_minutes", sa.Integer, nullable=False),
        sa.Column("status", sa.String(10), nullable=False),
        sa.Column("done", sa.Integer, nullable=False, server_default="0"),
        sa.Column("error", sa.String(60), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_lesson_draft_job_course", "lesson_draft_job", ["course_id"])


def downgrade() -> None:
    op.drop_index("ix_lesson_draft_job_course", table_name="lesson_draft_job")
    op.drop_table("lesson_draft_job")
