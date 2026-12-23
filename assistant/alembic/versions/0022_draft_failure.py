"""Retain draft failures independently of the current draft status."""
from alembic import op
import sqlalchemy as sa

revision = "0022_draft_failure"
down_revision = "0021_turn_identity"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "lesson_draft_failure",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("draft_id", sa.String(36), sa.ForeignKey("lesson_draft.id", ondelete="CASCADE"), nullable=False),
        sa.Column("scene_number", sa.Integer()),
        sa.Column("error", sa.String(60), nullable=False),
        sa.Column("reason", sa.Text()),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_lesson_draft_failure_draft_id", "lesson_draft_failure", ["draft_id"])


def downgrade() -> None:
    op.drop_table("lesson_draft_failure")
