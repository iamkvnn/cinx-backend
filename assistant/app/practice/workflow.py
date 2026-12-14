"""The practice job as a DBOS workflow: excerpts picked once, then one durable step per few questions."""

from dbos import DBOS, SetWorkflowID

from app.core.database import SessionLocal
from app.knowledge.service import KnowledgeService
from app.practice.entities import PracticeJob
from app.practice.service import PRACTICE_PARALLEL, excerpts, finish, produce_wave


@DBOS.step()
async def pick_step(job_id: str) -> list[list[str]]:
    async with SessionLocal() as db:
        job = await db.get(PracticeJob, job_id)
        if job is None:
            return []
        return [list(pair) for pair in await excerpts(db, job.course_id, job.topic, job.requested, KnowledgeService(db))]


@DBOS.step(retries_allowed=True, max_attempts=3, interval_seconds=2.0, backoff_rate=2.0)
async def question_step(job_id: str, wave: list[list]) -> str:
    return await produce_wave(SessionLocal, job_id, wave)


@DBOS.step()
async def finish_step(job_id: str, error: str | None) -> None:
    await finish(SessionLocal, job_id, error)


@DBOS.workflow()
async def practice_workflow(job_id: str) -> str:
    try:
        picked = await pick_step(job_id)
        items = [[index, source, excerpt] for index, (source, excerpt) in enumerate(picked)]
        for start in range(0, len(items), PRACTICE_PARALLEL):
            if await question_step(job_id, items[start:start + PRACTICE_PARALLEL]) == "stopped":
                break
        await finish_step(job_id, None)
        return "finished"
    except Exception as exc:
        await finish_step(job_id, type(exc).__name__)
        return "failed"


async def start_practice(job_id: str) -> None:
    """One workflow per job, keyed by its id: a second start of the same job joins the first."""
    with SetWorkflowID(f"practice-{job_id}"):
        await DBOS.start_workflow_async(practice_workflow, job_id)
