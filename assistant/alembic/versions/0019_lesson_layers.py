"""One authoring path and layered layouts: the draft carries its own layout set and the course set's hints; the batch
drafting table goes.

`layout_set` is the lesson's own layout set (BR-AIS-29). `layout_hints` is what the background job needs of the course's
layout set to pick a slot per scene (the job holds no user token to read the style): per kind, each variant's id, name,
`useWhen` and illustration flag. `lesson_draft_job` held dev data only (UC-AIC-06 is dropped, BR-AIC-19).

Revision ID: 0019_lesson_layers
Revises: 0018_models
"""

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql


revision = "0019_lesson_layers"
down_revision = "0018_models"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("lesson_draft", sa.Column("layout_set", postgresql.JSONB, nullable=True))
    op.add_column("lesson_draft", sa.Column("layout_hints", postgresql.JSONB, nullable=True))
    op.drop_index("ix_lesson_draft_job_course", table_name="lesson_draft_job")
    op.drop_table("lesson_draft_job")


def downgrade() -> None:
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
    op.drop_column("lesson_draft", "layout_hints")
    op.drop_column("lesson_draft", "layout_set")
