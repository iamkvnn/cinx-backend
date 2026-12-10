import asyncio
import logging
from contextlib import asynccontextmanager, suppress
from datetime import timedelta

from anyio import to_thread
from dbos import DBOS
from fastapi import FastAPI, HTTPException, Response
from fastapi.exceptions import RequestValidationError
from prometheus_client import CONTENT_TYPE_LATEST, generate_latest
from sqlalchemy import text

import app.capabilities  # noqa: F401  registers capabilities and action types
import app.suggestions.catalog  # noqa: F401  registers the background suggestion kinds
from app.core import http_clients
from app.actions.service import ActionService
from app.billing.credits import CreditService
from app.api.actions import router as actions_router
from app.agent.registry import registry
from app.agent.runtime import turn_deadline
from app.api.chat import router as chat_router, turn_runner
from app.api.governance import router as governance_router
from app.api.instructor import router as instructor_router
from app.api.lab_drafts import router as lab_drafts_router
from app.api.lesson_drafts import internal_router as internal_lesson_drafts_router, router as lesson_drafts_router
from app.api.memory import router as memory_router
from app.api.models import router as models_router
from app.api.models_admin import router as models_admin_router
from app.api.internal_reminders import router as internal_reminders_router
from app.api.reports import router as reports_router
from app.api.suggestions import router as suggestions_router
from app.core.config import settings
from app.core.database import SessionLocal, engine, import_entities
from app.core.logging import CorrelationMiddleware, configure_logging
from app.core.telemetry import configure_tracing
from app.core.problem import (
    ProblemDetailException,
    http_exception_handler,
    problem_detail_exception_handler,
    validation_exception_handler,
)
from app.messaging.consumer import Consumers
from app.knowledge.transcripts import TranscriptIndexer, reindex_due
from app.materials.service import extract_pending
from app.memory.service import MemoryService
from app.suggestions.workflow import register_queue as register_suggestion_queue
from app.reports.service import AnswerReportService
from app.messaging.relay import OutboxRelay


logger = logging.getLogger(__name__)


async def housekeeping_forever() -> None:
    # a hold outlives the longest turn (a path built phase by phase), or a live turn would lose it
    abandoned_after = timedelta(seconds=2 * turn_deadline(registry.all()))
    ticks = 0
    while True:
        try:
            async with SessionLocal() as db:
                await ActionService(db).expire_due()
            async with SessionLocal() as db:
                await CreditService(db).release_abandoned(abandoned_after)
            # memories unused for twelve months go; hourly is plenty for a yearly rule
            if ticks % 60 == 0:
                async with SessionLocal() as db:
                    await MemoryService(db).purge_stale()
                async with SessionLocal() as db:
                    await AnswerReportService(db).purge_stale()
        except Exception:
            logger.exception("Housekeeping failed")
        ticks += 1
        await asyncio.sleep(60)


async def materials_forever() -> None:
    while True:
        try:
            await extract_pending(SessionLocal)
        except Exception:
            logger.exception("Material extraction loop failed")
        await asyncio.sleep(10)


async def transcripts_forever() -> None:
    indexer = TranscriptIndexer(SessionLocal)
    while True:
        try:
            await reindex_due(SessionLocal, indexer)
        except Exception:
            logger.exception("Transcript re-index loop failed")
        await asyncio.sleep(15)


def _dbos_url() -> str:
    # DBOS opens its own connections; it takes a plain postgresql:// URL.
    return settings.database_url.replace("postgresql+psycopg://", "postgresql://")


@asynccontextmanager
async def lifespan(app: FastAPI):
    configure_logging()
    import_entities()
    to_thread.current_default_thread_limiter().total_tokens = settings.THREADPOOL_SIZE
    DBOS(config={
        "name": "cinx-assistant",
        "system_database_url": _dbos_url(),
        "dbos_system_schema": settings.DBOS_SYSTEM_SCHEMA,
        "application_version": "1",
    })
    DBOS.launch()
    await register_suggestion_queue()
    await turn_runner.sweep()
    tasks = [
        asyncio.create_task(OutboxRelay(SessionLocal).run()),
        asyncio.create_task(Consumers(SessionLocal).run()),
        asyncio.create_task(housekeeping_forever()),
        asyncio.create_task(transcripts_forever()),
        asyncio.create_task(materials_forever()),
    ]
    yield
    await turn_runner.shutdown()
    for task in tasks:
        task.cancel()
        with suppress(asyncio.CancelledError):
            await task
    await http_clients.close_all()
    DBOS.destroy()
    await engine.dispose()


app = FastAPI(title="CINX Assistant", lifespan=lifespan)
app.add_middleware(CorrelationMiddleware)
configure_tracing(app)
app.add_exception_handler(ProblemDetailException, problem_detail_exception_handler)
app.add_exception_handler(HTTPException, http_exception_handler)
app.add_exception_handler(RequestValidationError, validation_exception_handler)
app.include_router(chat_router)
app.include_router(actions_router)
app.include_router(governance_router)
app.include_router(memory_router)
app.include_router(instructor_router)
app.include_router(lab_drafts_router)
app.include_router(lesson_drafts_router)
app.include_router(internal_lesson_drafts_router)
app.include_router(reports_router)
app.include_router(internal_reminders_router)
app.include_router(suggestions_router)
app.include_router(models_router)
app.include_router(models_admin_router)


@app.get("/health/live", include_in_schema=False)
async def live() -> dict:
    return {"status": "UP"}


@app.get("/health/ready", include_in_schema=False)
async def ready() -> Response:
    try:
        async with engine.connect() as connection:
            await connection.execute(text("SELECT 1"))
    except Exception:
        return Response('{"status":"DOWN"}', status_code=503, media_type="application/json")
    return Response('{"status":"UP"}', media_type="application/json")


@app.get("/metrics", include_in_schema=False)
def metrics() -> Response:
    # Scraped inside the network; the gateway does not route it.
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)
