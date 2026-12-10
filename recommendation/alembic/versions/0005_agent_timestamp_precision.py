"""Store agent message and run times with microseconds.

Whole-second times made a user message and the assistant reply of a quick
turn equal, so history ordered by time came back in an arbitrary order.
"""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import mysql

revision = "0005_agent_timestamp_precision"
down_revision = "0004_agent_tables"
branch_labels = None
depends_on = None

PRECISE_COLUMNS = (
    ("agent_messages", "created_at"),
    ("agent_runs", "created_at"),
    ("agent_runs", "updated_at"),
)


def upgrade():
    for table, column in PRECISE_COLUMNS:
        op.alter_column(
            table,
            column,
            existing_type=sa.DateTime(),
            type_=mysql.DATETIME(fsp=6),
            existing_nullable=True,
        )


def downgrade():
    for table, column in PRECISE_COLUMNS:
        op.alter_column(
            table,
            column,
            existing_type=mysql.DATETIME(fsp=6),
            type_=sa.DateTime(),
            existing_nullable=True,
        )
