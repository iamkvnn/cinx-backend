"""Request identity across sessions and a single active turn per session."""

from alembic import op
import sqlalchemy as sa

revision = "0021_turn_identity"
down_revision = "0020_session_course"
branch_labels = None
depends_on = None


def upgrade() -> None:
    duplicate = op.get_bind().execute(sa.text(
        "SELECT session_id FROM agent_turn WHERE status = 'RUNNING' "
        "GROUP BY session_id HAVING COUNT(*) > 1 LIMIT 1"
    )).first()
    if duplicate:
        raise RuntimeError("Reconcile duplicate RUNNING turns before applying 0021_turn_identity")
    unique = sa.inspect(op.get_bind()).get_unique_constraints("ai_suggestion")
    legacy = next(item for item in unique if item["column_names"] == ["source_event_id"])
    with op.batch_alter_table("ai_suggestion", naming_convention={"uq": "uq_%(table_name)s_%(column_0_name)s"}) as batch:
        batch.drop_constraint(legacy["name"] or "uq_ai_suggestion_source_event_id", type_="unique")
        batch.create_unique_constraint("uq_suggestion_kind_event", ["kind", "source_event_id"])
        batch.add_column(sa.Column("input_hash", sa.String(64), nullable=True))
    op.add_column("agent_session", sa.Column("context_reset_at", sa.DateTime(timezone=True), nullable=True))
    op.add_column("agent_session", sa.Column("scope_id", sa.String(64), nullable=True))
    op.create_table("agent_session_source",
                    sa.Column("session_id", sa.String(36), sa.ForeignKey("agent_session.id", ondelete="CASCADE"), primary_key=True),
                    sa.Column("document_id", sa.String(160), primary_key=True))
    op.create_index("ix_agent_session_source_document_id", "agent_session_source", ["document_id"])
    # Only infer a legacy scope when all recorded IDs agree. Ambiguous sessions
    # stay outside automatic restoration and are never assigned to a guessed course.
    session = sa.table("agent_session", sa.column("id"), sa.column("placement"),
                       sa.column("course_id"), sa.column("scope_id"))
    turn = sa.table("agent_turn", sa.column("session_id"), sa.column("context", sa.JSON()))
    for target, field, placements in [
        (session.c.course_id, "courseId", ["lesson_player", "lab_player", "instructor_course",
                                          "instructor_grading", "instructor_lesson_draft", "instructor_qna"]),
        (session.c.scope_id, "lessonId", ["lab_player", "instructor_lesson_draft"]),
        (session.c.scope_id, "submissionId", ["instructor_grading"]),
        (session.c.scope_id, "questionId", ["instructor_qna"]),
        (session.c.scope_id, "courseId", ["admin_course_review"]),
        (session.c.scope_id, "reportId", ["admin_reports"]),
    ]:
        value = sa.func.nullif(turn.c.context[field].as_string(), "")
        inferred = (sa.select(sa.func.min(value)).where(turn.c.session_id == session.c.id)
                    .having(sa.func.count(sa.distinct(value)) == 1, sa.func.length(sa.func.min(value)) <= 64)
                    .correlate(session).scalar_subquery())
        op.execute(sa.update(session).where(session.c.placement.in_(placements), target.is_(None))
                   .values({target: inferred}))
    for name, size in (("request_owner_id", 64), ("client_request_id", 120),
                       ("request_fingerprint", 64), ("retry_of_turn_id", 36)):
        op.add_column("agent_turn", sa.Column(name, sa.String(size), nullable=True))
    op.create_index("uq_agent_turn_request", "agent_turn", ["request_owner_id", "client_request_id"], unique=True)
    op.create_index("uq_agent_turn_retry", "agent_turn", ["retry_of_turn_id"], unique=True)
    op.create_index("uq_agent_turn_running", "agent_turn", ["session_id"], unique=True,
                    postgresql_where=sa.text("status = 'RUNNING'"), sqlite_where=sa.text("status = 'RUNNING'"))


def downgrade() -> None:
    if op.get_bind().execute(sa.text(
        "SELECT source_event_id FROM ai_suggestion GROUP BY source_event_id HAVING COUNT(*) > 1 LIMIT 1"
    )).first():
        raise RuntimeError("Resolve multi-kind events before restoring legacy uniqueness")
    with op.batch_alter_table("ai_suggestion") as batch:
        batch.drop_constraint("uq_suggestion_kind_event", type_="unique")
        batch.create_unique_constraint("uq_ai_suggestion_source_event_id", ["source_event_id"])
        batch.drop_column("input_hash")
    op.drop_table("agent_session_source")
    op.drop_column("agent_session", "context_reset_at")
    op.drop_column("agent_session", "scope_id")
    for index in ("uq_agent_turn_running", "uq_agent_turn_retry", "uq_agent_turn_request"):
        op.drop_index(index, table_name="agent_turn")
    for name in ("retry_of_turn_id", "request_fingerprint", "client_request_id", "request_owner_id"):
        op.drop_column("agent_turn", name)
