"""A background suggestion as a DBOS workflow on its own queue, so at most SUGGESTION_CONCURRENCY run beside chat."""

from dbos import DBOS, SetWorkflowID

from app.core.config import settings
from app.core.database import SessionLocal
from app.suggestions.service import prepare, produce, release


QUEUE = "suggestions"


@DBOS.step(retries_allowed=True, max_attempts=3, interval_seconds=5.0, backoff_rate=2.0)
async def prepare_step(suggestion_id: str) -> str | None:
    return await prepare(SessionLocal, suggestion_id)


@DBOS.step(retries_allowed=True, max_attempts=2, interval_seconds=10.0, backoff_rate=2.0)
async def produce_step(suggestion_id: str, reservation: str) -> str:
    return await produce(SessionLocal, suggestion_id, reservation)


@DBOS.step()
async def release_step(suggestion_id: str, reservation: str | None, error: str) -> None:
    await release(SessionLocal, suggestion_id, reservation, error)


@DBOS.workflow()
async def suggestion_workflow(suggestion_id: str) -> str:
    reservation = None
    try:
        reservation = await prepare_step(suggestion_id)
        if reservation is None:
            return "skipped"
        return await produce_step(suggestion_id, reservation)
    except Exception as exc:
        await release_step(suggestion_id, reservation, type(exc).__name__)
        return "failed"


async def register_queue() -> None:
    """After DBOS.launch(): a queue is a row in the system database, not a module-level object."""
    await DBOS.register_queue_async(QUEUE, global_concurrency=settings.SUGGESTION_CONCURRENCY)


async def start_suggestion(suggestion_id: str) -> None:
    """One workflow per suggestion, keyed by its id: a redelivered event joins the first."""
    with SetWorkflowID(f"suggestion-{suggestion_id}"):
        await DBOS.enqueue_workflow_async(QUEUE, suggestion_workflow, suggestion_id)
