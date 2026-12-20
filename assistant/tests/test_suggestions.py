"""Background suggestions: one per event, gated before any model call, one quota unit per suggestion made."""

import json
from datetime import datetime, timezone
import unittest
from types import SimpleNamespace

from pydantic import BaseModel
from pydantic_ai import ModelRetry
from pydantic_ai.usage import RunUsage
from sqlalchemy import func, select

from tests import support

import app.suggestions.catalog  # noqa: F401  registers the real kinds
from app.billing.entities import CreditCounter, CreditReservation
from app.core.business_time import business_now
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.messaging.consumer import PermanentFailure, handle_suggestion
from app.security.auth import RequestUser
from app.suggestions.catalog.grading import GradingSuggestion, _every_criterion_once
from app.suggestions.entities import AiAutomationSetting, AiSuggestion
from app.suggestions.kinds import KINDS, Inputs, Kind, SkipSuggestion, Subject, register
from app.suggestions.service import prepare, produce, record, release


QUOTA = "assistant.qna-drafts"


class Draft(BaseModel):
    text: str


async def _read(subject: Subject) -> Inputs:
    if subject.subject_id == "gone":
        raise SkipSuggestion("GONE")
    return Inputs(owner_id="owner-1", data={"question": subject.subject_id})


async def _produce(inputs: Inputs, model) -> tuple[Draft, RunUsage]:
    return Draft(text=f"nháp cho {inputs.data['question']}"), RunUsage(input_tokens=2000, output_tokens=500)


# a stand-in kind: real gate and quota, fake inputs and model; its switch is the course check's (on by default)
TEST_KIND = KINDS.get("TEST_DRAFT") or register(Kind(
    id="TEST_DRAFT", routing_key="test.question.created", capability_id="admin.course_check", quota_key=QUOTA,
    viewer="EDITOR", setting_scope="COURSE", default_on=True, max_per_subject=1, max_per_course_day=None,
    max_per_actor_day=2,
    subject=lambda p: Subject("QUESTION", str(p["questionId"]), str(p["courseId"]), actor_id=p.get("askedBy")),
    read=_read, produce=_produce,
))


def model(_tier):
    return SimpleNamespace(model_name="test-model")


class SuggestionGateTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def grant(self, limit: int, key: str = QUOTA):
        await support.grant_credits(self.sessions, "owner-1", limit=limit, key=key, unit="REQUEST")

    async def event(self, event_id: str, question: str = "q1", asker: str = "learner-1", kind: Kind = TEST_KIND,
                    **payload) -> AiSuggestion:
        body = payload or {"questionId": question, "courseId": "c1", "askedBy": asker}
        return await record(self.sessions, kind, body, event_id)

    async def row(self, suggestion_id: str) -> AiSuggestion:
        async with self.sessions() as db:
            return await db.get(AiSuggestion, suggestion_id)

    async def counter(self) -> CreditCounter | None:
        async with self.sessions() as db:
            return await db.scalar(select(CreditCounter).where(CreditCounter.user_id == "owner-1",
                                                               CreditCounter.feature_key == QUOTA))

    async def suggest(self, event_id: str, **kwargs) -> AiSuggestion:
        row = await self.event(event_id, **kwargs)
        reservation = await prepare(self.sessions, row.id)
        if reservation:
            await produce(self.sessions, row.id, reservation, model_resolver=model)
        return await self.row(row.id)

    # TC-AIR-08-01
    async def test_a_redelivered_event_makes_one_suggestion(self):
        first = await self.event("ev-1")
        again = await self.event("ev-1")
        self.assertEqual(again.id, first.id)
        async with self.sessions() as db:
            self.assertEqual(await db.scalar(select(func.count()).select_from(AiSuggestion)), 1)

    async def test_a_redelivery_after_the_run_starts_nothing(self):
        await self.grant(10)
        await self.suggest("ev-1")
        self.assertIsNone(await self.event("ev-1"))

    async def test_a_suggestion_made_charges_one_unit_whatever_its_tokens(self):
        await self.grant(10)
        made = await self.suggest("ev-1")
        self.assertEqual(made.status, "READY")
        self.assertEqual(made.payload, {"text": "nháp cho q1"})
        self.assertEqual(made.owner_user_id, "owner-1")
        # weights 1 in, 4 out: (2000 x 1 + 500 x 4) / 1000 = 4 credits kept for the budget, the quota charged 1
        self.assertEqual(made.credits, 4)
        counter = await self.counter()
        self.assertEqual((counter.used, counter.reserved), (1, 0))

    async def test_a_spent_month_skips_before_anything_is_held(self):
        await self.grant(10)
        # all 10 spent on earlier days of this month, none today, so the daily share is not what stops it
        async with self.sessions() as db:
            db.add(CreditCounter(user_id="owner-1", feature_key=QUOTA, period_key=f"CM:{business_now(support_now()):%Y-%m}",
                                 used=10, reserved=0))
            await db.commit()
        skipped = await self.suggest("ev-2", question="q2", asker="learner-2")
        self.assertEqual((skipped.status, skipped.skip_reason), ("SKIPPED", "QUOTA"))
        async with self.sessions() as db:
            self.assertIsNone(await db.get(CreditReservation, f"suggestion-{skipped.id}"))

    async def test_a_plan_granting_zero_is_not_in_plan(self):
        # Free grants 0 grading suggestions: the feature exists with no limit
        await self.grant(0)
        skipped = await self.suggest("ev-1")
        self.assertEqual(skipped.skip_reason, "NOT_IN_PLAN")

    async def test_a_plan_without_the_feature_is_not_in_plan(self):
        await self.grant(300, key="assistant.credits")
        skipped = await self.suggest("ev-1")
        self.assertEqual(skipped.skip_reason, "NOT_IN_PLAN")

    async def test_a_question_gets_one_draft(self):
        await self.grant(10)
        await self.suggest("ev-1", question="q1")
        again = await self.suggest("ev-2", question="q1", asker="learner-2")
        self.assertEqual(again.skip_reason, "SPAM_SUBJECT")

    async def test_one_asker_gets_two_drafts_a_day(self):
        await self.grant(100)
        for index in range(2):
            self.assertEqual((await self.suggest(f"ev-{index}", question=f"q{index}")).status, "READY")
        third = await self.suggest("ev-3", question="q3")
        self.assertEqual(third.skip_reason, "SPAM_ACTOR")

    async def test_one_owner_spends_a_fifth_of_the_month_in_a_day(self):
        await self.grant(10)
        # a fifth of 10 is 2: the third of the day waits for tomorrow
        for index in range(2):
            self.assertEqual((await self.suggest(f"ev-{index}", question=f"q{index}", asker=f"l{index}")).status, "READY")
        third = await self.suggest("ev-3", question="q3", asker="l3")
        self.assertEqual(third.skip_reason, "DAILY_SHARE")
        self.assertEqual((await self.counter()).used, 2)

    async def test_a_course_switched_off_makes_nothing(self):
        await self.grant(10)
        async with self.sessions() as db:
            db.add(AiAutomationSetting(scope_type="COURSE", scope_id="c1", kind="TEST_DRAFT", enabled=False,
                                       updated_by="owner-1", updated_at=support_now()))
            await db.commit()
        skipped = await self.suggest("ev-1")
        self.assertEqual(skipped.skip_reason, "SWITCHED_OFF")
        self.assertIsNone(await self.counter())

    async def test_a_capability_an_admin_turned_off_makes_nothing(self):
        await self.grant(10)
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled("admin.course_check", False, "admin-1", "test")
        skipped = await self.suggest("ev-1")
        self.assertEqual(skipped.skip_reason, "DISABLED")

    async def test_a_subject_that_is_gone_is_skipped(self):
        await self.grant(10)
        skipped = await self.suggest("ev-1", question="gone")
        self.assertEqual(skipped.skip_reason, "GONE")

    async def test_a_failed_run_charges_nothing(self):
        await self.grant(10)
        row = await self.event("ev-1")
        reservation = await prepare(self.sessions, row.id)
        await release(self.sessions, row.id, reservation, "TimeoutError")
        failed = await self.row(row.id)
        self.assertEqual((failed.status, failed.error), ("FAILED", "TimeoutError"))
        counter = await self.counter()
        self.assertEqual((counter.used, counter.reserved), (0, 0))

    async def test_grading_waits_for_the_admin_then_for_the_assignment(self):
        grading = KINDS["GRADING"]
        await self.grant(50, key="assistant.grading-suggestions")
        payload = {"submissionId": "s1", "courseId": "c1", "assignmentId": "asg-1"}
        first = await record(self.sessions, grading, payload, "ev-g1")
        self.assertIsNone(await prepare(self.sessions, first.id))
        self.assertEqual((await self.row(first.id)).skip_reason, "DISABLED")

        async with self.sessions() as db:
            await GovernanceService(db).set_enabled("instructor.grading_assist", True, "admin-1", "legal ok")
        second = await record(self.sessions, grading, {**payload, "submissionId": "s2"}, "ev-g2")
        self.assertIsNone(await prepare(self.sessions, second.id))
        # on by the admin, still off until the instructor switches the assignment on
        self.assertEqual((await self.row(second.id)).skip_reason, "SWITCHED_OFF")


def support_now():
    from datetime import datetime, timezone
    return datetime.now(timezone.utc)


class SuggestionConsumerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.started: list[str] = []

    async def start(self, suggestion_id: str) -> None:
        self.started.append(suggestion_id)

    async def test_an_event_no_kind_takes_never_retries(self):
        with self.assertRaises(PermanentFailure):
            await handle_suggestion(self.sessions, b"{}", "nobody.listens", "ev-1", start=self.start)

    async def test_a_redelivered_event_is_started_once_it_has_run(self):
        body = json.dumps({"questionId": "q1", "courseId": "c1"}).encode()
        self.assertEqual(await handle_suggestion(self.sessions, body, "test.question.created", "ev-1", start=self.start), "queued")
        async with self.sessions() as db:
            row = await db.scalar(select(AiSuggestion))
            row.status = "READY"
            await db.commit()
        self.assertEqual(await handle_suggestion(self.sessions, body, "test.question.created", "ev-1", start=self.start), "duplicate")
        self.assertEqual(self.started, [row.id])

    async def test_an_event_missing_its_subject_never_retries(self):
        with self.assertRaises(PermanentFailure):
            await handle_suggestion(self.sessions, b'{"courseId": "c1"}', "test.question.created", "ev-1", start=self.start)


class GradingOutputTest(unittest.TestCase):
    def ctx(self):
        return SimpleNamespace(deps={"criteria": {"cr1": 4.0, "cr2": 3.0}})

    def test_every_criterion_must_be_scored(self):
        output = GradingSuggestion(criterionScores=[{"criterionId": "cr1", "points": 3, "reason": "Đúng 3NF."}],
                                   feedback="Tốt.")
        with self.assertRaises(ModelRetry):
            _every_criterion_once(self.ctx(), output)

    def test_points_past_a_criterions_maximum_are_refused(self):
        output = GradingSuggestion(criterionScores=[
            {"criterionId": "cr1", "points": 4.5, "reason": "Rất tốt."},
            {"criterionId": "cr2", "points": 3, "reason": "Đủ ràng buộc."},
        ], feedback="Tốt.")
        with self.assertRaises(ModelRetry):
            _every_criterion_once(self.ctx(), output)

    def test_a_full_score_on_every_criterion_is_kept(self):
        output = GradingSuggestion(criterionScores=[
            {"criterionId": "cr1", "points": 4, "reason": "Đúng 3NF."},
            {"criterionId": "cr2", "points": 3, "reason": "Đủ ràng buộc."},
        ], feedback="Tốt.")
        self.assertIs(_every_criterion_once(self.ctx(), output), output)


class SuggestionApiTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    # TC-AI-08-01
    async def test_only_a_ready_suggestion_takes_an_outcome(self):
        from app.api.suggestions import OutcomeRequest, record_outcome

        reviewer = RequestUser("a1", "t", frozenset(), frozenset({"learning.course.review.any"}), False)
        async with self.sessions() as db:
            db.add(AiSuggestion(id="sg-pending", kind="COURSE_CHECK", subject_type="COURSE", subject_id="c1", course_id="c1", status="PENDING", credits=0, source_event_id="ev-pending", created_at=datetime.now(timezone.utc), updated_at=datetime.now(timezone.utc)))
            db.add(AiSuggestion(id="sg-ready", kind="COURSE_CHECK", subject_type="COURSE", subject_id="c1", course_id="c1", status="READY", credits=0, source_event_id="ev-ready", created_at=datetime.now(timezone.utc), updated_at=datetime.now(timezone.utc)))
            await db.commit()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as refused:
                await record_outcome("sg-pending", OutcomeRequest(outcome="ACCEPTED"), db=db, user=reviewer)
        self.assertEqual(refused.exception.code, "SUGGESTION_NOT_READY")
        async with self.sessions() as db:
            self.assertIsNone((await db.get(AiSuggestion, "sg-pending")).outcome)
            await record_outcome("sg-ready", OutcomeRequest(outcome="DISMISSED"), db=db, user=reviewer)
            self.assertEqual((await db.get(AiSuggestion, "sg-ready")).outcome, "DISMISSED")

    async def test_a_course_check_needs_the_review_permission(self):
        from app.api.suggestions import latest_suggestion

        instructor = RequestUser("i1", "t", frozenset(), frozenset({"assistant.agent.use.instructor"}), False)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as refused:
                await latest_suggestion(kind="COURSE_CHECK", subjectId="c1", db=db, user=instructor)
        self.assertEqual(refused.exception.status, 403)

    async def test_a_draft_needs_the_instructor_assistant(self):
        from app.api.suggestions import latest_suggestion

        learner = RequestUser("l1", "t", frozenset(), support.LEARNER_PERMISSIONS, False)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as refused:
                await latest_suggestion(kind="QNA_DRAFT", subjectId="q1", db=db, user=learner)
        self.assertEqual(refused.exception.status, 403)

    async def test_a_kind_is_switched_only_at_its_own_scope(self):
        from app.api.suggestions import SwitchRequest, set_automation

        instructor = RequestUser("i1", "t", frozenset(), frozenset({"assistant.agent.use.instructor"}), False)
        request = SwitchRequest(scope="ASSIGNMENT", scopeId="asg-1", courseId="c1", kind="QNA_DRAFT", enabled=True)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as refused:
                await set_automation(request=request, db=db, user=instructor)
        self.assertEqual(refused.exception.code, "SCOPE_NOT_SWITCHABLE")


if __name__ == "__main__":
    unittest.main()
