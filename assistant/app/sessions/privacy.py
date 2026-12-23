"""Drop derived context while retaining the user's visible conversation history."""
from datetime import datetime, timezone

from sqlalchemy import delete, select, update

from app.sessions.entities import AgentSession, SessionSource


async def invalidate_documents(db, ids):
    if not ids:
        return
    affected = select(SessionSource.session_id).where(SessionSource.document_id.in_(ids))
    await db.execute(update(AgentSession).where(AgentSession.id.in_(affected)).values(
        context_reset_at=datetime.now(timezone.utc), summary=None, summary_turn_id=None,
        last_capability_id=None, compacted_messages=0).execution_options(synchronize_session=False))
    await db.execute(delete(SessionSource).where(SessionSource.document_id.in_(ids)))


async def invalidate_context(db, *, learner=None, course=None):
    if not learner and not course:
        raise ValueError("Context invalidation needs a scope")
    scope = (AgentSession.user_id == learner) & (AgentSession.persona == "learner") if learner else (
        AgentSession.course_id == course)
    await db.execute(update(AgentSession).where(scope).values(
        context_reset_at=datetime.now(timezone.utc), summary=None, summary_turn_id=None,
        last_capability_id=None, compacted_messages=0))
