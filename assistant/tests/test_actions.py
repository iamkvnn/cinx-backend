import unittest
import uuid
from datetime import datetime, timedelta, timezone

from pydantic import BaseModel
from sqlalchemy import select

from tests import support


PATH = {"title": "P", "items": [{"courseId": "c1", "lessonId": "c1-l1"}]}


class Note(BaseModel):
    text: str


def registry_with_reviewed_note():
    """learning_path.create (self) plus a permission-approved, MFA-gated note."""
    from app.actions.types import ActionType, ActionTypeRegistry, ApproverRule, action_types

    types = ActionTypeRegistry()
    types.register(action_types.get("learning_path.create"))

    async def execute(payload, key, token, client):
        return {"ok": True}

    types.register(ActionType(
        id="note.publish", target_service="learning", payload_model=Note, approver_rule=ApproverRule.PERMISSION,
        approver_permission="learning.community.moderate.any", requires_mfa=True,
        preview=lambda p: {"text": p.text}, execute=execute,
    ))
    return types


class ActionServiceTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.types = registry_with_reviewed_note()
        self.runs: list[tuple[str, str]] = []

    async def runner(self, action_id, token):
        from app.actions.entities import PendingAction

        self.runs.append((action_id, token))
        # like the executor, claim the approval; an unclaimed one is reopened for a new decision
        async with self.sessions() as db:
            (await db.get(PendingAction, action_id)).status = "EXECUTING"
            await db.commit()

    async def propose(self, type_id="learning_path.create", payload=PATH, actor=None, session_id=None):
        from app.actions.service import ActionService

        async with self.sessions() as db:
            return await ActionService(db, types=self.types).propose(
                type_id=type_id, payload=payload, actor=actor or support.user("u1"), persona="learner",
                capability_id="learner.learning_path", allowed_types=frozenset({type_id}),
                session_id=session_id or f"s-{uuid.uuid4()}",
            )

    async def test_new_proposal_retires_the_pending_one_in_the_same_session(self):
        from app.actions.entities import ActionAudit, PendingAction

        first = await self.propose(session_id="s1")
        elsewhere = await self.propose(session_id="s2")
        second = await self.propose(session_id="s1")
        async with self.sessions() as db:
            statuses = {a.id: (a.status, a.decision_reason) for a in (await db.scalars(select(PendingAction))).all()}
            audit = [a.event for a in (await db.scalars(
                select(ActionAudit).where(ActionAudit.pending_action_id == first.id).order_by(ActionAudit.id))).all()]
        self.assertEqual(statuses[first.id], ("REJECTED", "superseded"))
        self.assertEqual(statuses[second.id][0], "PENDING")
        self.assertEqual(statuses[elsewhere.id][0], "PENDING")
        self.assertEqual(audit, ["PROPOSED", "SUPERSEDED"])

    async def test_other_action_groups_are_not_superseded(self):
        from app.actions.entities import PendingAction

        note = await self.propose("note.publish", {"text": "x"}, session_id="s1")
        await self.propose(session_id="s1")
        async with self.sessions() as db:
            self.assertEqual((await db.get(PendingAction, note.id)).status, "PENDING")

    # TC-AI-03-01
    async def test_propose_stores_pending_with_versioned_key_and_audit(self):
        from app.actions.entities import ActionAudit

        action = await self.propose()
        self.assertEqual(action.status, "PENDING")
        self.assertEqual(action.idempotency_key, f"assistant-action:{action.id}:v1")
        self.assertEqual(action.preview["lessonCount"], 1)
        async with self.sessions() as db:
            events = [a.event for a in (await db.scalars(select(ActionAudit))).all()]
        self.assertEqual(events, ["PROPOSED"])
        self.assertEqual(self.runs, [], "a proposal must not reach the business service")

    async def test_propose_rejects_type_the_capability_does_not_declare(self):
        from app.actions.service import ActionService

        async with self.sessions() as db:
            with self.assertRaises(ValueError):
                await ActionService(db, types=self.types).propose(
                    type_id="note.publish", payload={"text": "x"}, actor=support.user(), persona="learner",
                    capability_id="learner.learning_path", allowed_types=frozenset({"learning_path.create"}),
                    session_id=None,
                )

    async def test_propose_rejects_invalid_payload(self):
        with self.assertRaises(ValueError):
            await self.propose(payload={"title": "P", "items": []})

    async def test_self_action_is_hidden_from_other_users(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u2"), 1)
        # Concealed as 404, not 403: another user must not learn the action exists.
        self.assertEqual(raised.exception.status, 404)
        self.assertEqual(self.runs, [])

    # TC-AI-03-01.1
    async def test_approve_runs_with_the_approvers_token(self):
        from app.actions.service import ActionService

        action = await self.propose()
        approver = support.user("u1", token="approver-token")
        async with self.sessions() as db:
            approved = await ActionService(db, self.runner, self.types).approve(action.id, approver, 1)
        self.assertEqual(approved.status, "EXECUTING")
        self.assertEqual(approved.decided_by, "u1")
        self.assertEqual(self.runs, [(action.id, "approver-token")])

    async def test_stale_version_conflicts(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 2)
        self.assertEqual((raised.exception.status, raised.exception.code), (409, "CONFLICT"))

    async def test_second_decision_is_refused(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        async with self.sessions() as db:
            await ActionService(db, self.runner, self.types).reject(action.id, support.user("u1"), 1, "no")
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 1)
        self.assertEqual(raised.exception.code, "ACTION_NOT_PENDING")
        self.assertEqual(self.runs, [])

    async def test_reject_announces_final_state_in_outbox(self):
        from app.actions.service import ActionService
        from app.messaging.entities import OutboxEvent

        action = await self.propose()
        async with self.sessions() as db:
            await ActionService(db, self.runner, self.types).reject(action.id, support.user("u1"), 1, "not now")
            event = (await db.scalars(select(OutboxEvent))).one()
        self.assertEqual((event.routing_key, event.event_type), ("assistant.action.decided", "AssistantActionDecided"))
        self.assertEqual(event.payload["status"], "REJECTED")
        self.assertEqual(event.payload["decidedBy"], "u1")

    # TC-AI-03-02
    async def test_expired_action_cannot_be_approved_and_is_marked(self):
        from app.actions.entities import PendingAction
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        async with self.sessions() as db:
            row = await db.get(PendingAction, action.id)
            row.expires_at = datetime.now(timezone.utc) - timedelta(seconds=1)
            await db.commit()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 1)
        self.assertEqual(raised.exception.code, "ACTION_EXPIRED")
        async with self.sessions() as db:
            self.assertEqual((await db.get(PendingAction, action.id)).status, "EXPIRED")

    # TC-AI-03-02
    async def test_an_action_whose_capability_was_switched_off_is_refused_and_expired(self):
        import app.capabilities  # noqa: F401  registers the capabilities the governance switch reads
        from app.actions.entities import PendingAction
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException
        from app.governance.service import GovernanceService

        action = await self.propose()
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled("learner.learning_path", False, "admin-1", "test")
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 1)
        self.assertEqual(raised.exception.code, "CAPABILITY_DISABLED")
        async with self.sessions() as db:
            self.assertEqual((await db.get(PendingAction, action.id)).status, "EXPIRED")
        self.assertEqual(self.runs, [])

    async def test_expire_due_only_touches_past_pending_actions(self):
        from app.actions.entities import PendingAction
        from app.actions.service import ActionService

        due, fresh = await self.propose(), await self.propose()
        async with self.sessions() as db:
            (await db.get(PendingAction, due.id)).expires_at = datetime.now(timezone.utc) - timedelta(minutes=1)
            await db.commit()
        async with self.sessions() as db:
            self.assertEqual(await ActionService(db, types=self.types).expire_due(), 1)
        async with self.sessions() as db:
            self.assertEqual((await db.get(PendingAction, due.id)).status, "EXPIRED")
            self.assertEqual((await db.get(PendingAction, fresh.id)).status, "PENDING")

    async def test_permission_rule_needs_the_permission(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose("note.publish", {"text": "hello"})
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("x"), 1)
        self.assertEqual(raised.exception.status, 404)

        moderator = support.user("m1", permissions={"learning.community.moderate.any"})
        async with self.sessions() as db:
            approved = await ActionService(db, self.runner, self.types).approve(action.id, moderator, 1)
        self.assertEqual(approved.status, "EXECUTING")

    async def test_revise_bumps_version_and_key_and_keeps_it_pending(self):
        from app.actions.entities import ActionAudit
        from app.actions.service import ActionService

        action = await self.propose()
        changed = {"title": "Mới", "items": [{"courseId": "c1", "lessonId": "c1-l2"}, {"courseId": "c1", "lessonId": "c1-l1"}]}
        async with self.sessions() as db:
            revised = await ActionService(db, types=self.types).revise(action.id, support.user("u1"), 1, changed)
        self.assertEqual((revised.version, revised.status), (2, "PENDING"))
        # learning dedupes on the key: a new version must not replay the first one's path
        self.assertEqual(revised.idempotency_key, f"assistant-action:{action.id}:v2")
        self.assertEqual(revised.preview["lessonCount"], 2)
        async with self.sessions() as db:
            events = [a.event for a in (await db.scalars(
                select(ActionAudit).where(ActionAudit.pending_action_id == action.id).order_by(ActionAudit.id))).all()]
        self.assertEqual(events, ["PROPOSED", "REVISED"])

    async def test_revise_refuses_stale_version_other_user_bad_payload_and_decided(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        cases = [
            (support.user("u1"), 2, PATH, 409, "CONFLICT"),
            (support.user("u2"), 1, PATH, 404, "RESOURCE_NOT_FOUND"),
            (support.user("u1"), 1, {"title": "x", "items": []}, 400, "VALIDATION_FAILED"),
        ]
        for caller, version, payload, status, code in cases:
            async with self.sessions() as db:
                with self.subTest(code=code), self.assertRaises(ProblemDetailException) as raised:
                    await ActionService(db, types=self.types).revise(action.id, caller, version, payload)
                self.assertEqual((raised.exception.status, raised.exception.code), (status, code))
        async with self.sessions() as db:
            await ActionService(db, self.runner, self.types).reject(action.id, support.user("u1"), 1, None)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, types=self.types).revise(action.id, support.user("u1"), 1, PATH)
        self.assertEqual(raised.exception.code, "ACTION_NOT_PENDING")

    async def test_approve_after_revise_needs_the_new_version(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        async with self.sessions() as db:
            await ActionService(db, types=self.types).revise(action.id, support.user("u1"), 1, PATH)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException):
                await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 1)
        async with self.sessions() as db:
            approved = await ActionService(db, self.runner, self.types).approve(action.id, support.user("u1"), 2)
        self.assertEqual(approved.status, "EXECUTING")

    async def test_list_filters_by_session(self):
        from app.actions.service import ActionService

        mine = await self.propose(session_id="s-a")
        await self.propose(session_id="s-b")
        async with self.sessions() as db:
            ids = [a.id for a in await ActionService(db, types=self.types).list_visible(support.user("u1"), None, 50, "s-a")]
        self.assertEqual(ids, [mine.id])

    async def test_list_shows_own_and_reviewable_actions_only(self):
        from app.actions.service import ActionService

        mine = await self.propose(actor=support.user("u1"))
        await self.propose(actor=support.user("u2"))
        review = await self.propose("note.publish", {"text": "x"}, actor=support.user("u3"))
        moderator = support.user("u1", permissions={"learning.community.moderate.any"})
        async with self.sessions() as db:
            ids = {a.id for a in await ActionService(db, types=self.types).list_visible(moderator, None, 50)}
        self.assertEqual(ids, {mine.id, review.id})

    async def test_revisions_keep_every_version_with_its_author(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        action = await self.propose()
        changed = {"title": "Mới", "items": [{"courseId": "c1", "lessonId": "c1-l2"}]}
        async with self.sessions() as db:
            await ActionService(db, types=self.types).revise(action.id, support.user("u1"), 1, changed)
        async with self.sessions() as db:
            rows = await ActionService(db, types=self.types).revisions(action.id, support.user("u1"))
        self.assertEqual([(r.version, r.author, r.payload["title"]) for r in rows], [(1, "ASSISTANT", "P"), (2, "LEARNER", "Mới")])
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, types=self.types).revisions(action.id, support.user("u2"))
        self.assertEqual(raised.exception.status, 404)


class DraftTest(unittest.IsolatedAsyncioTestCase):
    """A learner starting a path draft by hand, without an agent turn."""

    async def asyncSetUp(self):
        import app.capabilities  # noqa: F401  registers learner.learning_path and its action types
        from app.agent.registry import registry

        self.sessions = await support.memory_store(self)
        self.capability = registry.get("learner.learning_path")

    async def draft(self, payload=PATH, type_id="learning_path.create", session_id=None, actor=None):
        from app.actions.service import ActionService

        async with self.sessions() as db:
            return await ActionService(db).draft(capability=self.capability, type_id=type_id, payload=payload,
                                                 actor=actor or support.user("u1"), session_id=session_id)

    async def test_draft_without_a_session_opens_one_for_the_learner(self):
        from app.actions.entities import ActionRevision
        from app.sessions.entities import AgentSession

        action = await self.draft()
        async with self.sessions() as db:
            session = await db.get(AgentSession, action.session_id)
            revision = await db.get(ActionRevision, (action.id, 1))
        self.assertEqual((session.user_id, session.persona, session.placement, session.title), ("u1", "learner", "learning_path", "P"))
        self.assertEqual((action.status, action.capability_id, revision.author), ("PENDING", "learner.learning_path", "LEARNER"))

    async def test_origins_name_who_wrote_the_first_version(self):
        from app.actions.service import ActionService

        mine = await self.draft()
        async with self.sessions() as db:
            service = ActionService(db)
            proposed = await service.propose(type_id="learning_path.create", payload=PATH, actor=support.user("u1"),
                                             persona="learner", capability_id="learner.learning_path",
                                             allowed_types=frozenset({"learning_path.create"}), session_id="s-ai")
        async with self.sessions() as db:
            origins = await ActionService(db).origins([mine.id, proposed.id, "missing"])
        self.assertEqual(origins, {mine.id: "LEARNER", proposed.id: "ASSISTANT"})

    async def test_draft_in_the_same_session_supersedes_the_pending_one(self):
        from app.actions.entities import PendingAction

        first = await self.draft()
        second = await self.draft(session_id=first.session_id)
        async with self.sessions() as db:
            retired = await db.get(PendingAction, first.id)
        self.assertEqual((retired.status, retired.decision_reason), ("REJECTED", "superseded"))
        self.assertEqual(second.session_id, first.session_id)

    async def test_draft_refuses_foreign_session_unknown_type_and_bad_payload(self):
        from app.core.problem import ProblemDetailException

        theirs = await self.draft(actor=support.user("u2"))
        cases = [
            ({"session_id": theirs.session_id}, 404, "RESOURCE_NOT_FOUND"),
            ({"type_id": "note.publish"}, 400, "VALIDATION_FAILED"),
            ({"payload": {"title": "x", "items": []}}, 400, "VALIDATION_FAILED"),
        ]
        for kwargs, status, code in cases:
            with self.subTest(kwargs=kwargs), self.assertRaises(ProblemDetailException) as raised:
                await self.draft(**kwargs)
            self.assertEqual((raised.exception.status, raised.exception.code), (status, code))


if __name__ == "__main__":
    unittest.main()
