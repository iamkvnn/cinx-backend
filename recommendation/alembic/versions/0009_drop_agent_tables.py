"""Drop the tables of the agent this service no longer has; the assistant owns conversations now.

Their rows are lost: nothing reads them, and the assistant keeps its own history.
"""

import sqlalchemy as sa
from alembic import op

revision = "0009_drop_agent_tables"
down_revision = "0008_user_learning_profile"
branch_labels = None
depends_on = None


def upgrade():
    tables = set(sa.inspect(op.get_bind()).get_table_names())
    for name in ("agent_runs", "agent_messages", "agent_sessions"):
        if name in tables:
            op.drop_table(name)


def downgrade():
    # nothing to restore: the code that wrote them is gone
    pass
