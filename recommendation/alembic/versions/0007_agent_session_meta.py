"""Agent sessions become the drafts of the learning-path workspace.

A session now records how it started (``source``: AI or MANUAL), whether its
commit creates a path or edits one (``mode``: CREATE or EDIT) and, for an
edit, which learning path.  Rows written before this keep NULL and read as an
AI session that creates.  ``(user_id, updated_at)`` backs the drafts list.
"""

import sqlalchemy as sa
from alembic import op

revision = "0007_agent_session_meta"
down_revision = "0006_event_inbox_interactions"
branch_labels = None
depends_on = None


def upgrade():
    columns = {column["name"] for column in sa.inspect(op.get_bind()).get_columns("agent_sessions")}
    for column in (
        sa.Column("source", sa.String(16), nullable=True),
        sa.Column("mode", sa.String(16), nullable=True),
        sa.Column("learning_path_id", sa.String(255), nullable=True),
    ):
        if column.name not in columns:
            op.add_column("agent_sessions", column)

    indexes = {index["name"] for index in sa.inspect(op.get_bind()).get_indexes("agent_sessions")}
    if "idx_agent_session_user_updated" not in indexes:
        op.create_index("idx_agent_session_user_updated", "agent_sessions", ["user_id", "updated_at"])


def downgrade():
    # Session metadata is user data; drop it only through an approved forward migration.
    pass
