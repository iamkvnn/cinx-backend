"""AI lesson drafts: a script of scenes per lesson, and the scenes each change replaced.

Revision ID: 0016_lesson_draft
Revises: 0015_lab_draft
"""

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql


revision = "0016_lesson_draft"
down_revision = "0015_lab_draft"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "lesson_draft",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("course_id", sa.String(64), nullable=False),
        sa.Column("lesson_id", sa.String(64), nullable=False),
        sa.Column("lesson_type", sa.String(10), nullable=False),
        sa.Column("created_by", sa.String(64), nullable=False),
        sa.Column("owner_id", sa.String(64), nullable=False),
        sa.Column("brief", sa.Text, nullable=False),
        sa.Column("language", sa.String(10), nullable=False),
        sa.Column("target_minutes", sa.Integer, nullable=False),
        sa.Column("voice", sa.String(40), nullable=True),
        sa.Column("status", sa.String(10), nullable=False),
        sa.Column("error", sa.String(60), nullable=True),
        sa.Column("reason", sa.Text, nullable=True),
        sa.Column("scenes", postgresql.JSONB, nullable=False, server_default="[]"),
        sa.Column("version", sa.Integer, nullable=False, server_default="1"),
        sa.Column("model", sa.String(120), nullable=True),
        sa.Column("credits", sa.Integer, nullable=False, server_default="0"),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("lesson_id", name="uq_lesson_draft_lesson"),
    )
    op.create_index("ix_lesson_draft_course", "lesson_draft", ["course_id"])
    op.create_table(
        "lesson_draft_revision",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("draft_id", sa.String(36), sa.ForeignKey("lesson_draft.id", ondelete="CASCADE"), nullable=False),
        sa.Column("version", sa.Integer, nullable=False),
        sa.Column("scenes", postgresql.JSONB, nullable=False),
        sa.Column("actor", sa.String(10), nullable=False),
        sa.Column("actor_id", sa.String(64), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_lesson_draft_revision_draft", "lesson_draft_revision", ["draft_id", "version"])


def downgrade() -> None:
    op.drop_index("ix_lesson_draft_revision_draft", table_name="lesson_draft_revision")
    op.drop_table("lesson_draft_revision")
    op.drop_index("ix_lesson_draft_course", table_name="lesson_draft")
    op.drop_table("lesson_draft")
