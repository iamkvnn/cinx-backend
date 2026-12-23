"""The first lesson draft as a DBOS workflow: one durable step writes the scenes, one closes a job that died."""

import logging
from datetime import timedelta

from dbos import DBOS, SetWorkflowID
from sqlalchemy import select

from app.core.database import SessionLocal
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.service import _fail, dispatch, finish, now, produce_first_draft


@DBOS.step(retries_allowed=True, max_attempts=2, interval_seconds=5.0, backoff_rate=2.0)
async def lesson_draft_step(draft_id: str, run_id: str | None = None) -> str:
    return await produce_first_draft(SessionLocal, draft_id, run_id=run_id or "legacy")


@DBOS.step()
async def lesson_finish_step(draft_id: str, error: str, run_id: str | None = None) -> None:
    await finish(SessionLocal, draft_id, error, run_id or "legacy")


@DBOS.workflow()
async def lesson_draft_workflow(draft_id: str, run_id: str | None = None) -> str:
    try:
        return await lesson_draft_step(draft_id, run_id)
    except Exception as exc:
        logging.getLogger(__name__).warning("Draft workflow failed draft=%s exception=%s", draft_id, type(exc).__name__)
        await lesson_finish_step(draft_id, type(exc).__name__, run_id)
        return "failed"


async def start_lesson_draft(draft_id: str, run_id: str) -> None:
    with SetWorkflowID(f"lesson-draft-{draft_id}-{run_id}"):
        await DBOS.start_workflow_async(lesson_draft_workflow, draft_id, run_id)


async def recover_dispatches() -> None:
    async with SessionLocal() as db:
        # Also close abandoned drafts from before dispatch tracking. The deadline
        # measures inactivity since the last saved scene, not total writing time.
        cutoff = now() - timedelta(hours=1)
        stale = (await db.scalars(select(LessonDraft.id).where(
            LessonDraft.status == "DRAFTING", LessonDraft.updated_at < cutoff
        ))).all()
        for draft_id in stale:
            draft = await db.get(LessonDraft, draft_id, with_for_update=True, populate_existing=True)
            if draft and draft.status == "DRAFTING" and draft.updated_at.replace(tzinfo=cutoff.tzinfo) < cutoff:
                await _fail(db, draft, "TIMEOUT", "Draft progress stopped. Retry from the last saved scene.")
            else:
                await db.commit()
        pending = (await db.execute(select(LessonDraft.id, LessonDraft.run_id).where(
            LessonDraft.status == "DRAFTING", LessonDraft.dispatch_pending.is_(True)
        ).order_by(LessonDraft.created_at))).all()
        await db.commit()
        for draft_id, run_id in pending:
            await dispatch(db, draft_id, run_id)
