"""The first lesson draft as a DBOS workflow: one durable step writes the scenes, one closes a job that died."""

import time

from dbos import DBOS, SetWorkflowID

from app.core.database import SessionLocal
from app.lesson_drafts.service import finish, produce_first_draft


@DBOS.step(retries_allowed=True, max_attempts=2, interval_seconds=5.0, backoff_rate=2.0)
async def lesson_draft_step(draft_id: str) -> str:
    return await produce_first_draft(SessionLocal, draft_id)


@DBOS.step()
async def lesson_finish_step(draft_id: str, error: str) -> None:
    await finish(SessionLocal, draft_id, error)


@DBOS.workflow()
async def lesson_draft_workflow(draft_id: str) -> str:
    try:
        return await lesson_draft_step(draft_id)
    except Exception as exc:
        await lesson_finish_step(draft_id, type(exc).__name__)
        return "failed"


async def start_lesson_draft(draft_id: str, retry: bool = False) -> None:
    """One workflow per draft, keyed by its id: a second start of the same draft joins the first.
    A retry of a failed draft gets a fresh key, or it would join the finished run and write nothing."""
    key = f"lesson-draft-{draft_id}" + (f"-retry-{int(time.time())}" if retry else "")
    with SetWorkflowID(key):
        await DBOS.start_workflow_async(lesson_draft_workflow, draft_id)
