import json
import unittest

from sqlalchemy import select

from tests import support


PATH = {"title": "P", "items": [{"courseId": "c1", "lessonId": "c1-l2"}, {"courseId": "c1", "lessonId": "c1-l1"}]}


class ActionExecutorTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.actions.service import ActionService

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            self.action = await ActionService(db).propose(
                type_id="learning_path.create", payload=PATH, actor=support.user("u1"), persona="learner",
                capability_id="learner.learning_path", allowed_types=frozenset({"learning_path.create"}), session_id="s1",
            )
            # This fixture starts at the handoff after the approval transaction.
            self.action.status = "APPROVED"
            self.action.decided_by = "u1"
            await db.commit()

    def executor(self, requests, status=200):
        from app.actions.execution import ActionExecutor
        from app.tools.http import ServiceClient

        self.exchanger = support.FakeExchanger()
        client = ServiceClient(self.exchanger, transport=support.learning_transport(requests, status))
        return ActionExecutor(self.sessions, client=client)

    async def stored(self):
        from app.actions.entities import PendingAction

        async with self.sessions() as db:
            return await db.get(PendingAction, self.action.id)

    async def test_executes_once_with_key_order_and_exchanged_approver_token(self):
        requests = []
        executor = self.executor(requests)

        self.assertEqual(await executor.execute(self.action.id, "approver-token"), "EXECUTED")
        self.assertEqual(await executor.execute(self.action.id, "approver-token"), "EXECUTED")

        self.assertEqual(len(requests), 1)
        sent = requests[0]
        self.assertEqual(sent.headers["idempotency-key"], f"assistant-action:{self.action.id}:v1")
        self.assertEqual(sent.headers["authorization"], "Bearer exchanged:approver-token")
        self.assertEqual(self.exchanger.calls, [("approver-token", "cinx-api")])
        # Study order is the proposal order: c1-l2 first, numbered from 1.
        body = json.loads(sent.content)
        self.assertEqual([(i["lessonId"], i["orderIndex"]) for i in body["items"]], [("c1-l2", 1), ("c1-l1", 2)])
        stored = await self.stored()
        self.assertEqual(stored.result["learningPathId"], "p1")

    async def test_no_token_after_recovery_fails_without_calling_upstream(self):
        requests = []
        status = await self.executor(requests).execute(self.action.id, None)

        self.assertEqual(status, "FAILED")
        self.assertEqual(requests, [])
        self.assertEqual((await self.stored()).error_code, "REAPPROVAL_REQUIRED")

    async def test_upstream_refusal_fails_with_its_code_and_announces(self):
        from app.messaging.entities import OutboxEvent

        status = await self.executor([], status=409).execute(self.action.id, "t")

        self.assertEqual(status, "FAILED")
        self.assertEqual((await self.stored()).error_code, "LEARNING_PATH_ALREADY_ACTIVE")
        async with self.sessions() as db:
            event = (await db.scalars(select(OutboxEvent))).one()
        self.assertEqual(event.payload["status"], "FAILED")

    async def test_upstream_outage_checks_the_operation_without_resubmitting(self):
        requests = []
        executor = self.executor(requests, status=503)
        self.assertEqual(await executor.execute(self.action.id, "t"), "FAILED")
        self.assertEqual((await self.stored()).error_code, "RECONCILIATION_REQUIRED")
        self.assertEqual([request.method for request in requests], ["POST", "GET"])
        self.assertEqual(requests[-1].url.params["operationId"], self.action.idempotency_key)

    async def test_audit_records_each_transition(self):
        from app.actions.entities import ActionAudit

        await self.executor([]).execute(self.action.id, "t")
        async with self.sessions() as db:
            events = [a.event for a in (await db.scalars(select(ActionAudit).order_by(ActionAudit.id))).all()]
        self.assertEqual(events, ["PROPOSED", "EXECUTED"])


if __name__ == "__main__":
    unittest.main()
