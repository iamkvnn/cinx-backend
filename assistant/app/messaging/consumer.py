"""RabbitMQ consumers: each message applied once by eventId, acknowledged only after commit."""

import asyncio
import json
import logging
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from datetime import datetime, timezone

import aio_pika
from cinx_messaging import (
    DEAD_LETTERED,
    dead_letter,
    declare_retry_queue,
    original_routing_key,
    retry_or_dead_letter,
)
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.billing.projection import InvalidSnapshot, apply_snapshot, parse_time
from app.core.config import settings
from app.knowledge.embedder import Embedder
from app.knowledge.entities import EventInbox
from app.knowledge.service import KnowledgeService
from app.knowledge.transcripts import request_reindex
from app.lesson_drafts.service import drop_for_lesson
from app.suggestions.kinds import KINDS, for_routing_key
from app.suggestions.service import record
from app.suggestions.workflow import start_suggestion


logger = logging.getLogger(__name__)
POLICY_PUBLISHED = "user.policy.published"
POLICY_ARCHIVED = "user.policy.archived"


class PermanentFailure(ValueError):
    """The message can never apply; redelivery would not help."""


def _payload(body: bytes) -> dict:
    try:
        event = json.loads(body)
    except ValueError as exc:
        raise PermanentFailure("Body is not JSON") from exc
    payload = event.get("payload") if isinstance(event, dict) and isinstance(event.get("payload"), dict) else event
    if not isinstance(payload, dict):
        raise PermanentFailure("Body is not an object")
    return payload


async def handle(sessions: async_sessionmaker[AsyncSession], body: bytes,
                 clock: Callable[[], datetime] = lambda: datetime.now(timezone.utc)) -> str:
    """Entitlement snapshot (commerce.subscription.entitlements.changed)."""
    payload = _payload(body)
    async with sessions() as db:
        try:
            outcome = await apply_snapshot(db, payload, clock())
        except InvalidSnapshot as exc:
            raise PermanentFailure(str(exc)) from exc
        await db.commit()
    return outcome


async def handle_policy(sessions: async_sessionmaker[AsyncSession], body: bytes, routing_key: str, event_id: str,
                        embedder: Embedder | None = None) -> str:
    """user.policy.published / archived from the user service."""
    payload = _payload(body)
    document_id = str(payload.get("documentId") or "")
    if not document_id or not event_id:
        raise PermanentFailure("documentId and eventId are required")
    async with sessions() as db:
        if await db.get(EventInbox, event_id) is not None:
            return "duplicate"
    if routing_key == POLICY_PUBLISHED and not (payload.get("title") and payload.get("content")):
        raise PermanentFailure("A published policy needs title and content")
    async with sessions() as db:
        service = KnowledgeService(db, embedder)
        if routing_key == POLICY_PUBLISHED:
            try:
                published_at = parse_time(payload.get("publishedAt"))
            except InvalidSnapshot as exc:
                raise PermanentFailure(str(exc)) from exc
            await service.replace_document(
                document_id=document_id, source_type=str(payload.get("sourceType") or "POLICY"),
                title=str(payload["title"]), content=str(payload["content"]), source_url=payload.get("sourceUrl"),
                version=payload.get("versionNumber"), published_at=published_at,
            )
            outcome = "applied"
        elif routing_key == POLICY_ARCHIVED:
            outcome = "archived" if await service.archive_document(document_id) else "absent"
        else:
            raise PermanentFailure(f"Unexpected routing key {routing_key}")
        db.add(EventInbox(event_id=event_id, consumer="policy", received_at=datetime.now(timezone.utc)))
        await db.commit()
    return outcome


async def handle_transcripts(sessions: async_sessionmaker[AsyncSession], body: bytes, event_id: str,
                             clock: Callable[[], datetime] = lambda: datetime.now(timezone.utc)) -> str:
    """learning.course.transcripts.changed: queue the course; app.knowledge.transcripts re-indexes it later."""
    payload = _payload(body)
    course_id = str(payload.get("courseId") or "")
    if not course_id or not event_id:
        raise PermanentFailure("courseId and eventId are required")
    async with sessions() as db:
        if await db.get(EventInbox, event_id) is not None:
            return "duplicate"
        await request_reindex(db, course_id, clock())
        db.add(EventInbox(event_id=event_id, consumer="transcripts", received_at=clock()))
        await db.commit()
    return "queued"


async def handle_lesson_deleted(sessions: async_sessionmaker[AsyncSession], body: bytes, event_id: str,
                                clock: Callable[[], datetime] = lambda: datetime.now(timezone.utc)) -> str:
    """learning.lesson.deleted: the lesson's AI draft goes with it (BR-AIC-21)."""
    lesson_id = str(_payload(body).get("lessonId") or "")
    if not lesson_id or not event_id:
        raise PermanentFailure("lessonId and eventId are required")
    async with sessions() as db:
        if await db.get(EventInbox, event_id) is not None:
            return "duplicate"
        db.add(EventInbox(event_id=event_id, consumer="lesson_deleted", received_at=clock()))
        await db.flush()
        return "dropped" if await drop_for_lesson(db, lesson_id) else "none"


async def handle_suggestion(sessions: async_sessionmaker[AsyncSession], body: bytes, routing_key: str, event_id: str,
                            start: Callable[[str], Awaitable[None]] = start_suggestion) -> str:
    """A domain event that starts a background suggestion: one row per eventId, then its workflow on the queue."""
    kind = for_routing_key(routing_key)
    if kind is None:
        raise PermanentFailure(f"No suggestion kind for {routing_key}")
    if not event_id:
        raise PermanentFailure("eventId is required")
    payload = _payload(body)
    try:
        row = await record(sessions, kind, payload, event_id)
    except (KeyError, TypeError) as exc:
        raise PermanentFailure(f"{kind.id} event lacks {exc}") from exc
    if row is None:
        return "duplicate"
    await start(row.id)
    return "queued"


@dataclass(frozen=True)
class Lane:
    name: str
    exchange: str
    queue: str
    dead_queue: str
    routing_keys: tuple[str, ...]
    # (body, routing key, event id) -> outcome
    handler: Callable[[bytes, str, str], Awaitable[str]]


def lanes(sessions: async_sessionmaker[AsyncSession]) -> list[Lane]:
    return [
        Lane("entitlement", settings.DOMAIN_EVENTS_EXCHANGE, settings.ENTITLEMENT_QUEUE, settings.ENTITLEMENT_DLQ,
             (settings.ENTITLEMENT_ROUTING_KEY,), lambda body, key, event_id: handle(sessions, body)),
        Lane("policy", settings.USER_EVENTS_EXCHANGE, settings.POLICY_QUEUE, settings.POLICY_DLQ,
             (POLICY_PUBLISHED, POLICY_ARCHIVED),
             lambda body, key, event_id: handle_policy(sessions, body, key, event_id)),
        Lane("transcripts", settings.DOMAIN_EVENTS_EXCHANGE, settings.TRANSCRIPT_QUEUE, settings.TRANSCRIPT_DLQ,
             (settings.TRANSCRIPT_ROUTING_KEY,),
             lambda body, key, event_id: handle_transcripts(sessions, body, event_id)),
        Lane("lesson_deleted", settings.DOMAIN_EVENTS_EXCHANGE, settings.LESSON_DELETED_QUEUE,
             settings.LESSON_DELETED_DLQ, (settings.LESSON_DELETED_ROUTING_KEY,),
             lambda body, key, event_id: handle_lesson_deleted(sessions, body, event_id)),
        *([Lane("suggestions", settings.LEARNING_EVENTS_EXCHANGE, settings.SUGGESTION_QUEUE, settings.SUGGESTION_DLQ,
                tuple(kind.routing_key for kind in KINDS.values()),
                lambda body, key, event_id: handle_suggestion(sessions, body, key, event_id))] if KINDS else []),
    ]


class Consumers:
    def __init__(self, sessions: async_sessionmaker[AsyncSession]):
        self.lanes = lanes(sessions)

    async def run(self) -> None:
        while True:
            try:
                connection = await aio_pika.connect_robust(
                    host=settings.RABBITMQ_HOST, port=settings.RABBITMQ_PORT,
                    login=settings.RABBITMQ_USER, password=settings.RABBITMQ_PASSWORD,
                )
                async with connection:
                    channel = await connection.channel()
                    await channel.set_qos(prefetch_count=10)
                    for lane in self.lanes:
                        await self._consume(channel, lane)
                    await asyncio.Future()  # consume until cancelled or disconnected
            except asyncio.CancelledError:
                raise
            except Exception:
                logger.exception("Consumers lost their broker connection; retrying")
                await asyncio.sleep(5)

    async def _consume(self, channel, lane: Lane) -> None:
        exchange = await channel.declare_exchange(lane.exchange, aio_pika.ExchangeType.TOPIC, durable=True)
        queue = await channel.declare_queue(lane.queue, durable=True)
        for key in lane.routing_keys:
            await queue.bind(exchange, routing_key=key)
        await channel.declare_queue(lane.dead_queue, durable=True)
        retry = await declare_retry_queue(channel, lane.queue)

        async def on_message(message):
            await self._process(channel, lane, message, retry.name)

        await queue.consume(on_message)

    async def _process(self, channel, lane: Lane, message, retry_queue: str) -> None:
        headers = dict(message.headers or {})
        event_id = str(headers.get("eventId") or message.message_id or "")
        routing_key = original_routing_key(headers, message)
        try:
            await lane.handler(message.body, routing_key, event_id)
        except PermanentFailure as exc:
            logger.warning("%s message %s cannot apply: %s", lane.name, event_id, exc)
            await dead_letter(channel, message, lane.dead_queue, headers, routing_key, **{"x-failure": str(exc)[:500]})
        except Exception as exc:
            outcome = await retry_or_dead_letter(
                channel, message, retry_queue=retry_queue, dead_queue=lane.dead_queue, headers=headers,
                routing_key=routing_key, dead_failure={"x-failure": str(exc)[:500]},
            )
            if outcome == DEAD_LETTERED:
                logger.error("%s message %s failed after retries: %s", lane.name, event_id, exc)
        await message.ack()
