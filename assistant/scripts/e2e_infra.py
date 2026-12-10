"""Infrastructure end-to-end check with a scripted model: no LLM, no tokens spent.

Needs a fresh Postgres with pgvector and a RabbitMQ, reached through the ASSISTANT_DB_* and RABBITMQ_*
settings, with `alembic upgrade head` already applied. Learning and token exchange are faked in process;
everything else is real: SQLAlchemy on Postgres, DBOS workflows, the audit trigger, the outbox relay
and the entitlement consumer.
"""

import asyncio
import json
import os
import sys
import uuid

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import aio_pika  # noqa: E402
from dbos import DBOS  # noqa: E402
from sqlalchemy import select, text  # noqa: E402

import app.capabilities  # noqa: E402,F401
from app.actions import workflow  # noqa: E402
from app.actions.entities import ActionAudit, PendingAction  # noqa: E402
from app.actions.service import ActionService  # noqa: E402
from app.billing.entities import CreditCounter  # noqa: E402
from app.core.config import settings  # noqa: E402
from app.core.database import SessionLocal, engine, import_entities  # noqa: E402
from app.governance.service import GovernanceService  # noqa: E402
from app.messaging.consumer import Consumers  # noqa: E402
from app.messaging.relay import OutboxRelay  # noqa: E402
from app.sessions.chat import ChatRequest, ChatService  # noqa: E402
from app.tools.http import ServiceClient  # noqa: E402
from tests import support  # noqa: E402


failures: list[str] = []


def check(label: str, ok: bool, detail: str = "") -> None:
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail and not ok else ""))
    if not ok:
        failures.append(label)


async def amqp():
    return await aio_pika.connect_robust(host=settings.RABBITMQ_HOST, port=settings.RABBITMQ_PORT,
                                         login=settings.RABBITMQ_USER, password=settings.RABBITMQ_PASSWORD)


async def deliver_entitlement(user_id: str) -> None:
    """Publish a Commerce-shaped snapshot and let the real consumer apply it."""
    consumer = asyncio.create_task(Consumers(SessionLocal).run())
    await asyncio.sleep(2)  # the consumer declares and binds its queue
    connection = await amqp()
    async with connection:
        channel = await connection.channel()
        exchange = await channel.declare_exchange(settings.DOMAIN_EVENTS_EXCHANGE, aio_pika.ExchangeType.TOPIC, durable=True)
        body = json.dumps(support.snapshot(user_id, limit=350, event_id=f"e2e-{uuid.uuid4()}")).encode()
        for _ in range(2):  # a redelivery must change nothing
            await exchange.publish(aio_pika.Message(body=body), routing_key=settings.ENTITLEMENT_ROUTING_KEY)
    for _ in range(20):
        await asyncio.sleep(0.5)
        async with SessionLocal() as db:
            inbox = (await db.execute(text("SELECT outcome FROM entitlement_inbox WHERE user_id = :u"), {"u": user_id})).all()
        if inbox:
            break
    consumer.cancel()
    check("entitlement snapshot applied once from RabbitMQ", [row[0] for row in inbox] == ["applied"], str(inbox))


async def main() -> int:
    import_entities()
    DBOS(config={"name": "cinx-assistant-e2e",
                 "system_database_url": settings.database_url.replace("postgresql+psycopg://", "postgresql://"),
                 "dbos_system_schema": settings.DBOS_SYSTEM_SCHEMA})
    DBOS.launch()
    client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
    workflow._executor.client = client  # learning is faked; the workflow, its steps and Postgres are real
    user = support.user(f"e2e-{uuid.uuid4().hex[:8]}", token="approver-token")

    async with SessionLocal() as db:
        await GovernanceService(db).accept_policy(user.user_id, 1)
    await deliver_entitlement(user.user_id)

    model, _ = support.scripted_model([
        ("select_capability", {"capability_id": "learner.learning_path"}),
        ("learning_get_course_curriculum", {"course_id": "c1"}),
        ("learning_path_propose", {"title": "E2E", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}),
        "Lộ trình đang chờ bạn duyệt.",
    ])
    chat = ChatService(SessionLocal, client=client, model_resolver=lambda tier: model)
    async with SessionLocal() as db:
        prepared = await chat.prepare(db, user, ChatRequest(message="lộ trình e2e"), "e2e-1")
    events = [e async for e in chat.stream(user, prepared)]
    required = [e for e in events if e["event"] == "action_required"]
    check("chat turn on Postgres proposes a pending action", len(required) == 1, str([e["event"] for e in events]))
    action_id = required[0]["data"]["pendingAction"]["id"]

    async with SessionLocal() as db:
        approved = await ActionService(db, runner=workflow.run_action).approve(action_id, user, 1)
    check("approval runs through the DBOS workflow to EXECUTED", approved.status == "EXECUTED", approved.status)
    status = await DBOS.get_workflow_status_async(f"action-{action_id}")
    check("workflow recorded as SUCCESS", status is not None and status.status == "SUCCESS", str(status and status.status))
    again = await DBOS.start_workflow_async(workflow.execute_action_workflow, action_id)
    check("rerunning the workflow does not execute twice", await again.get_result() == "EXECUTED")

    async with SessionLocal() as db:
        audit = [a.event for a in (await db.scalars(
            select(ActionAudit).where(ActionAudit.pending_action_id == action_id).order_by(ActionAudit.id))).all()]
    check("audit trail is PROPOSED, APPROVED, EXECUTED", audit == ["PROPOSED", "APPROVED", "EXECUTED"], str(audit))
    try:
        async with SessionLocal() as db:
            await db.execute(text("UPDATE action_audit SET detail = 'x' WHERE pending_action_id = :a"), {"a": action_id})
            await db.commit()
        check("audit trigger refuses UPDATE", False, "update went through")
    except Exception as exc:
        check("audit trigger refuses UPDATE", "append-only" in str(exc), str(exc)[:120])

    connection = await amqp()
    async with connection:
        channel = await connection.channel(publisher_confirms=True)
        exchange = await channel.declare_exchange(settings.DOMAIN_EVENTS_EXCHANGE, aio_pika.ExchangeType.TOPIC, durable=True)
        probe = await channel.declare_queue("", exclusive=True)
        await probe.bind(exchange, routing_key="assistant.action.decided")
        published = await OutboxRelay(SessionLocal).publish_batch(exchange)
        message = await probe.get(timeout=5, fail=False)
        check("outbox relayed to RabbitMQ", published >= 1 and message is not None, f"published={published}")
        if message is not None:
            body = json.loads(message.body)
            check("event carries headers and the final status",
                  message.headers.get("eventType") == "AssistantActionDecided" and body["status"] == "EXECUTED"
                  and body["pendingActionId"] == action_id, str(message.headers))
            await message.ack()

    async with SessionLocal() as db:
        counter = (await db.scalars(select(CreditCounter).where(CreditCounter.user_id == user.user_id))).one()
        action = await db.get(PendingAction, action_id)
    charged = events[-1]["data"].get("credits", 0)
    check("credits charged and the hold released", counter.used == charged >= 1 and counter.reserved == 0,
          f"used={counter.used} reserved={counter.reserved} charged={charged}")
    check("learning got the action's idempotency key", action.result and action.result.get("learningPathId") == "p1")

    DBOS.destroy()
    await engine.dispose()
    print(f"\n{len(failures)} failure(s)" if failures else "\nall checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
