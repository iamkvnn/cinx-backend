"""The lab draft as a DBOS workflow: one durable step writes the proposal, one closes a job that died."""

from dbos import DBOS, SetWorkflowID

from app.core.database import SessionLocal
from app.lab_drafts.service import finish, produce_draft


@DBOS.step(retries_allowed=True, max_attempts=2, interval_seconds=5.0, backoff_rate=2.0)
async def lab_draft_step(draft_id: str) -> str:
    return await produce_draft(SessionLocal, draft_id)


@DBOS.step()
async def lab_finish_step(draft_id: str, error: str) -> None:
    await finish(SessionLocal, draft_id, error)


@DBOS.workflow()
async def lab_draft_workflow(draft_id: str) -> str:
    try:
        return await lab_draft_step(draft_id)
    except Exception as exc:
        await lab_finish_step(draft_id, type(exc).__name__)
        return "failed"


async def start_lab_draft(draft_id: str) -> None:
    """One workflow per draft, keyed by its id: a second start of the same draft joins the first."""
    with SetWorkflowID(f"lab-draft-{draft_id}"):
        await DBOS.start_workflow_async(lab_draft_workflow, draft_id)
