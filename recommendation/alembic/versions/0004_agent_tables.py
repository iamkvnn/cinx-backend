"""Bring the agent tables under Alembic and add run replay columns.

The agent tables predate Alembic, so an existing installation already has
them while a fresh one does not.  Every step checks the live schema first;
MySQL 8.0 has no ``ADD COLUMN IF NOT EXISTS``.
"""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import mysql

revision = "0004_agent_tables"
down_revision = "0003_feature_period_boundaries"
branch_labels = None
depends_on = None


def upgrade():
    inspector = sa.inspect(op.get_bind())
    tables = set(inspector.get_table_names())

    if "agent_sessions" not in tables:
        op.create_table(
            "agent_sessions",
            sa.Column("id", sa.String(50), primary_key=True),
            sa.Column("user_id", sa.String(64), nullable=True),
            sa.Column("title", sa.String(255), nullable=True),
            sa.Column("state", mysql.JSON(), nullable=True),
            sa.Column("created_at", sa.DateTime(), nullable=True),
            sa.Column("updated_at", sa.DateTime(), nullable=True),
        )

    if "agent_messages" not in tables:
        op.create_table(
            "agent_messages",
            sa.Column("id", sa.String(50), primary_key=True),
            sa.Column("session_id", sa.String(50), nullable=False),
            sa.Column("role", sa.String(30), nullable=False),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("intent", sa.String(50), nullable=True),
            sa.Column("tool_calls", mysql.JSON(), nullable=True),
            sa.Column("citations", mysql.JSON(), nullable=True),
            sa.Column("created_at", sa.DateTime(), nullable=True),
        )
        op.create_index("idx_agent_message_session", "agent_messages", ["session_id"])
        op.create_index("idx_agent_message_created", "agent_messages", ["created_at"])

    if "agent_runs" not in tables:
        op.create_table(
            "agent_runs",
            sa.Column("id", sa.String(50), primary_key=True),
            sa.Column("session_id", sa.String(50), nullable=False),
            sa.Column("user_id", sa.String(64), nullable=True),
            sa.Column("reservation_id", sa.String(64), nullable=True),
            sa.Column("intent", sa.String(50), nullable=True),
            sa.Column("status", sa.String(50), nullable=False),
            sa.Column("trace", mysql.JSON(), nullable=True),
            sa.Column("error", mysql.JSON(), nullable=True),
            sa.Column("result", mysql.JSON(), nullable=True),
            sa.Column("created_at", sa.DateTime(), nullable=True),
            sa.Column("updated_at", sa.DateTime(), nullable=True),
        )
        op.create_index("idx_agent_run_session", "agent_runs", ["session_id"])
        op.create_index("idx_agent_run_status", "agent_runs", ["status"])
        op.create_index("idx_agent_run_reservation", "agent_runs", ["reservation_id"])
        return

    columns = {column["name"] for column in inspector.get_columns("agent_runs")}
    if "reservation_id" not in columns:
        op.add_column("agent_runs", sa.Column("reservation_id", sa.String(64), nullable=True))
    if "result" not in columns:
        op.add_column("agent_runs", sa.Column("result", mysql.JSON(), nullable=True))
    indexes = {index["name"] for index in inspector.get_indexes("agent_runs")}
    if "idx_agent_run_reservation" not in indexes:
        op.create_index("idx_agent_run_reservation", "agent_runs", ["reservation_id"])


def downgrade():
    # Agent history and replay results are retained on rollback; use a forward
    # migration for an approved cleanup.
    pass
