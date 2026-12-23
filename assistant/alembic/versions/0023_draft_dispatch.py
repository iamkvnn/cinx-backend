"""Persist draft dispatch intent alongside the approved outline."""
from alembic import op
import sqlalchemy as sa

revision = "0023_draft_dispatch"
down_revision = "0022_draft_failure"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("lesson_draft", sa.Column("run_id", sa.String(36)))
    op.add_column("lesson_draft", sa.Column("dispatch_pending", sa.Boolean(), nullable=False, server_default=sa.false()))


def downgrade() -> None:
    op.drop_column("lesson_draft", "dispatch_pending")
    op.drop_column("lesson_draft", "run_id")
