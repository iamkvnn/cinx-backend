"""An instructor conversation remembers its course, so the Studio reopens each course's own.

Revision ID: 0020_session_course
Revises: 0019_lesson_layers
"""

from alembic import op
import sqlalchemy as sa

revision = "0020_session_course"
down_revision = "0019_lesson_layers"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("agent_session", sa.Column("course_id", sa.String(64), nullable=True))
    op.create_index("ix_agent_session_course", "agent_session", ["user_id", "course_id", "updated_at"])


def downgrade() -> None:
    op.drop_index("ix_agent_session_course", table_name="agent_session")
    op.drop_column("agent_session", "course_id")
