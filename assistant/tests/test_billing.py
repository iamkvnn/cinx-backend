import json
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock

import httpx
from sqlalchemy import select

from tests import support


NOW = datetime(2026, 10, 8, 12, 0, tzinfo=timezone.utc)
EXPIRED = "2026-10-08T11:59:59Z"


async def commerce_down(user_id):
    from app.billing.rehydration import SnapshotUnavailable

    raise SnapshotUnavailable("commerce is unreachable")


def commerce_answer(user_id="u1", limit=350, **kwargs) -> dict:
    """What GET /internal/entitlements/users/{userId} returns: a snapshot without an eventId, in ApiResponse."""
    snapshot = support.snapshot(user_id, limit, **kwargs)
    del snapshot["eventId"]
    return {"success": True, "message": "Entitlement snapshot fetched successfully", "data": snapshot}


class CreditPriceTest(unittest.TestCase):
    def test_default_weights_price_output_four_times_input(self):
        from app.billing.credits import credits_for

        # ceil((24_000 x 1 + 2_400 x 4) / 1000) = ceil(33.6) = 34
        self.assertEqual(credits_for("any-model", 24_000, 2_400), 34)

    def test_no_tokens_cost_nothing_and_any_use_costs_one(self):
        from app.billing.credits import credits_for

        self.assertEqual(credits_for("m", 0, 0), 0)
        self.assertEqual(credits_for("m", 10, 0), 1)

    def test_configured_model_weights_apply(self):
        from app.billing.credits import credits_for
        from app.core.config import settings

        with mock.patch.object(settings, "LLM_MODEL_WEIGHTS", {"hosted-big": {"input": 3.0, "output": 15.0}}):
            # ceil((1_000 x 3 + 1_000 x 15) / 1000) = 18
            self.assertEqual(credits_for("hosted-big", 1_000, 1_000), 18)
            self.assertEqual(credits_for("other", 1_000, 1_000), 5)


class SnapshotProjectionTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def apply(self, payload):
        from app.billing.projection import apply_snapshot

        async with self.sessions() as db:
            outcome = await apply_snapshot(db, payload, NOW)
            await db.commit()
            return outcome

    async def limit(self, user_id="u1"):
        from app.billing.entities import UserFeature

        async with self.sessions() as db:
            return await db.get(UserFeature, (user_id, "assistant.credits"))

    async def test_redelivered_event_is_a_no_op(self):
        self.assertEqual(await self.apply(support.snapshot("u1", 350)), "applied")
        self.assertEqual(await self.apply(support.snapshot("u1", 999)), "duplicate")
        self.assertEqual((await self.limit()).quota_limit, 350)

    async def test_older_version_does_not_overwrite_newer(self):
        await self.apply(support.snapshot("u1", 500, version=5))
        outcome = await self.apply(support.snapshot("u1", 350, version=4, event_id="late"))
        self.assertEqual(outcome, "stale")
        self.assertEqual((await self.limit()).quota_limit, 500)

    async def test_newer_version_replaces_features(self):
        await self.apply(support.snapshot("u1", 350, version=1))
        await self.apply(support.snapshot("u1", 1000, version=2))
        self.assertEqual((await self.limit()).quota_limit, 1000)

    async def test_payload_without_identity_is_invalid(self):
        from app.billing.projection import InvalidSnapshot

        payload = support.snapshot("u1")
        del payload["userId"]
        with self.assertRaises(InvalidSnapshot):
            await self.apply(payload)

    async def test_offsetless_time_is_read_as_utc(self):
        from app.billing.projection import parse_time

        self.assertEqual(parse_time("2026-10-08T12:00:00"), NOW)


class CreditServiceTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.now = NOW

    def service(self, db):
        from app.billing.credits import CreditService
        from app.billing.rehydration import EntitlementRehydrator

        return CreditService(db, clock=lambda: self.now, rehydrator=EntitlementRehydrator(fetch=commerce_down))

    async def reserve(self, rid="r1", amount=60, user_id="u1"):
        async with self.sessions() as db:
            return await self.service(db).reserve(user_id, rid, amount)

    async def counter(self, user_id="u1", period="CM:2026-10"):
        from app.billing.entities import CreditCounter

        async with self.sessions() as db:
            return await db.get(CreditCounter, (user_id, "assistant.credits", period))

    async def test_without_a_projection_the_turn_waits_for_commerce(self):
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.reserve()
        self.assertEqual((raised.exception.status, raised.exception.code), (503, "ENTITLEMENT_PROJECTION_STALE"))

    async def test_expired_freshness_lease_is_stale(self):
        from app.core.problem import ProblemDetailException

        await support.grant_credits(self.sessions, "u1", reconcile_by="2026-10-08T11:59:59Z")
        with self.assertRaises(ProblemDetailException) as raised:
            await self.reserve()
        self.assertEqual(raised.exception.status, 503)

    async def test_grace_and_inactive_accounts_cannot_spend(self):
        from app.core.problem import ProblemDetailException

        for status in ("GRACE", "ENDED"):
            await support.grant_credits(self.sessions, status, status=status)
            with self.subTest(status=status), self.assertRaises(ProblemDetailException) as raised:
                await self.reserve(user_id=status)
            self.assertEqual(raised.exception.code, "FEATURE_NOT_ENTITLED")

    async def test_zero_limit_plan_is_not_entitled(self):
        from app.core.problem import ProblemDetailException

        await support.grant_credits(self.sessions, "u1", limit=0)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.reserve()
        self.assertEqual(raised.exception.code, "FEATURE_NOT_ENTITLED")

    # TC-AI-06-01
    async def test_settle_charges_actual_use_and_frees_the_rest(self):
        await support.grant_credits(self.sessions, "u1", limit=350)
        await self.reserve(amount=60)
        held = await self.counter()
        self.assertEqual((held.used, held.reserved), (0, 60))

        async with self.sessions() as db:
            self.assertEqual(await self.service(db).settle("r1", 34), 34)
        settled = await self.counter()
        self.assertEqual((settled.used, settled.reserved), (34, 0))

        async with self.sessions() as db:
            # Settling twice charges nothing more.
            self.assertEqual(await self.service(db).settle("r1", 50), 34)
        self.assertEqual((await self.counter()).used, 34)

    async def test_charge_never_exceeds_the_hold(self):
        await support.grant_credits(self.sessions, "u1", limit=350)
        await self.reserve(amount=60)
        async with self.sessions() as db:
            self.assertEqual(await self.service(db).settle("r1", 90), 60)

    async def test_last_credits_allow_a_smaller_hold_then_refuse(self):
        from app.core.problem import ProblemDetailException

        await support.grant_credits(self.sessions, "u1", limit=350)
        await self.reserve("r1", amount=60)
        async with self.sessions() as db:
            await self.service(db).settle("r1", 340)  # clamps to the 60 held
        await self.reserve("r2", amount=60)
        async with self.sessions() as db:
            await self.service(db).settle("r2", 60)
        # 120 used; three more turns of 60 bring it to 300.
        for i in range(3):
            await self.reserve(f"x{i}", amount=60)
            async with self.sessions() as db:
                await self.service(db).settle(f"x{i}", 60)
        last = await self.reserve("r3", amount=60)
        # 350 - 300 = 50 left, so the hold shrinks to 50.
        self.assertEqual(last.amount, 50)
        async with self.sessions() as db:
            await self.service(db).settle("r3", 50)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.reserve("r4")
        self.assertEqual((raised.exception.status, raised.exception.code), (429, "QUOTA_EXCEEDED"))

    async def test_open_holds_count_against_the_limit(self):
        from app.core.problem import ProblemDetailException

        await support.grant_credits(self.sessions, "u1", limit=100)
        await self.reserve("r1", amount=60)
        second = await self.reserve("r2", amount=60)
        self.assertEqual(second.amount, 40)  # 100 - 60 held
        with self.assertRaises(ProblemDetailException):
            await self.reserve("r3")

    async def test_unlimited_plan_holds_the_full_cap(self):
        await support.grant_credits(self.sessions, "u1", limit=None, unlimited=True)
        self.assertEqual((await self.reserve(amount=60)).amount, 60)

    async def test_subscription_period_counts_separately_from_calendar_month(self):
        await support.grant_credits(self.sessions, "u1", resetPolicy="SUBSCRIPTION_PERIOD",
                                    periodStart="2026-09-20T00:00:00Z", periodEnd="2026-10-20T00:00:00Z")
        reservation = await self.reserve()
        self.assertEqual(reservation.period_key, "SP:2026-09-20T00:00:00")

    # TC-AIR-06-02
    async def test_remaining_says_when_the_period_resets(self):
        # NOW is in October 2026, so a calendar-month plan resets on 1 November, 00:00 in Vietnam (17:00 UTC the day before).
        await support.grant_credits(self.sessions, "u1", limit=350)
        async with self.sessions() as db:
            self.assertEqual((await self.service(db).remaining("u1"))["resetsAt"], "2026-10-31T17:00:00+00:00")

    async def test_december_resets_in_january_and_subscription_period_at_its_end(self):
        await support.grant_credits(self.sessions, "u1", limit=350)
        await support.grant_credits(self.sessions, "u2", resetPolicy="SUBSCRIPTION_PERIOD",
                                    periodStart="2026-09-20T00:00:00Z", periodEnd="2026-10-20T00:00:00Z")
        self.now = datetime(2026, 12, 15, tzinfo=timezone.utc)
        async with self.sessions() as db:
            self.assertEqual((await self.service(db).remaining("u1"))["resetsAt"], "2026-12-31T17:00:00+00:00")
        self.now = NOW
        async with self.sessions() as db:
            self.assertEqual((await self.service(db).remaining("u2"))["resetsAt"], "2026-10-20T00:00:00+00:00")

    async def test_abandoned_holds_are_released_without_charge(self):
        await support.grant_credits(self.sessions, "u1")
        await self.reserve("old")
        self.now = NOW + timedelta(minutes=10)
        await self.reserve("fresh")
        async with self.sessions() as db:
            self.assertEqual(await self.service(db).release_abandoned(timedelta(minutes=5)), 1)
        counter = await self.counter()
        self.assertEqual((counter.used, counter.reserved), (0, 60))

    async def test_a_hold_with_its_own_deadline_outlives_the_default_window(self):
        await support.grant_credits(self.sessions, "u1")
        await self.reserve("turn", amount=60)
        async with self.sessions() as db:
            await self.service(db).reserve("u1", "practice", 10, hold_for=timedelta(minutes=20))
        self.now = NOW + timedelta(minutes=10)
        async with self.sessions() as db:
            self.assertEqual(await self.service(db).release_abandoned(timedelta(minutes=3)), 1)
            # the practice question finishes late and is still charged what it used
            self.assertEqual(await self.service(db).settle("practice", 4), 4)
        counter = await self.counter()
        self.assertEqual((counter.used, counter.reserved), (4, 0))

        async with self.sessions() as db:
            await self.service(db).reserve("u1", "stuck", 10, hold_for=timedelta(minutes=20))
        self.now = NOW + timedelta(minutes=31)
        async with self.sessions() as db:
            self.assertEqual(await self.service(db).release_abandoned(timedelta(minutes=3)), 1)
        counter = await self.counter()
        self.assertEqual((counter.used, counter.reserved), (4, 0))


class ChatCreditsTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)

    def service(self, steps):
        from app.sessions.chat import ChatService
        from app.tools.http import ServiceClient

        model, _ = support.scripted_model(steps)
        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
        return ChatService(self.sessions, client=client, model_resolver=lambda tier: model)

    async def test_turn_reports_and_charges_its_credits(self):
        from app.billing.entities import CreditCounter
        from app.sessions.chat import ChatRequest

        await support.grant_credits(self.sessions, "u1")
        service = self.service(["xin chào"])
        async with self.sessions() as db:
            prepared = await service.prepare(db, support.user("u1"), ChatRequest(message="hi"), "k1")
        events = [e async for e in service.stream(support.user("u1"), prepared)]
        charged = events[-1]["data"]["credits"]
        self.assertGreaterEqual(charged, 1)
        async with self.sessions() as db:
            counter = (await db.scalars(select(CreditCounter))).one()
        self.assertEqual((counter.used, counter.reserved), (charged, 0))

    async def test_no_credits_left_refuses_before_creating_a_turn(self):
        from app.core.problem import ProblemDetailException
        from app.sessions.chat import ChatRequest
        from app.sessions.entities import AgentTurn

        await support.grant_credits(self.sessions, "u1", limit=0)
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException):
                await self.service([]).prepare(db, support.user("u1"), ChatRequest(message="hi"), "k1")
        async with self.sessions() as db:
            self.assertEqual((await db.scalars(select(AgentTurn))).all(), [])

    async def test_failed_turn_retried_with_same_key_is_held_again(self):
        from app.billing.entities import CreditReservation
        from app.sessions.chat import ChatRequest

        await support.grant_credits(self.sessions, "u1")
        failing = self.service([("select_capability", {"capability_id": "learner.course_search"})]
                               + [("learning_search_courses", {"query": str(i)}) for i in range(30)])
        async with self.sessions() as db:
            first = await failing.prepare(db, support.user("u1"), ChatRequest(message="hi"), "k1")
        events = [e async for e in failing.stream(support.user("u1"), first)]
        self.assertEqual(events[-1]["event"], "error")

        async with self.sessions() as db:
            second = await self.service(["ok"]).prepare(
                db, support.user("u1"), ChatRequest(message="hi", sessionId=first.session_id), "k1")
        self.assertNotEqual(first.reservation_id, second.reservation_id)
        async with self.sessions() as db:
            statuses = {r.id: r.status for r in (await db.scalars(select(CreditReservation))).all()}
        # The failed attempt paid for the tokens it used; the retry holds afresh.
        self.assertEqual(statuses[first.reservation_id], "SETTLED")
        self.assertEqual(statuses[second.reservation_id], "RESERVED")


class EntitlementConsumerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def test_wrapped_or_bare_payload_applies_once(self):
        from app.messaging.consumer import handle

        body = json.dumps({"payload": support.snapshot("u1")}).encode()
        self.assertEqual(await handle(self.sessions, body, clock=lambda: NOW), "applied")
        self.assertEqual(await handle(self.sessions, json.dumps(support.snapshot("u1")).encode(), clock=lambda: NOW),
                         "duplicate")

    async def test_unparseable_or_invalid_body_is_permanent(self):
        from app.messaging.consumer import PermanentFailure, handle

        with self.assertRaises(PermanentFailure):
            await handle(self.sessions, b"not json")
        with self.assertRaises(PermanentFailure):
            await handle(self.sessions, json.dumps({"eventId": "x"}).encode())


class EntitlementRehydrationTest(unittest.IsolatedAsyncioTestCase):
    """A missing or expired projection is fetched from Commerce once and applied like a consumed event."""

    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.requests: list[httpx.Request] = []
        self.answers: list = []
        self.audiences: list[str] = []
        self.tick = 0.0
        token = mock.patch("app.billing.rehydration.service_access_token", self.fake_token)
        token.start()
        self.addCleanup(token.stop)

    async def fake_token(self, audience):
        self.audiences.append(audience)
        return "svc-token"

    def commerce(self, *answers):
        """Each answer is a response body, an HTTP status, or an exception the transport raises."""
        from app.billing.rehydration import EntitlementRehydrator, fetch_from_commerce

        self.answers = list(answers)

        def handler(request: httpx.Request) -> httpx.Response:
            self.requests.append(request)
            answer = self.answers.pop(0)
            if isinstance(answer, Exception):
                raise answer
            if isinstance(answer, int):
                return httpx.Response(answer, json={"code": "X", "detail": "no"})
            return httpx.Response(200, json=answer)

        transport = httpx.MockTransport(handler)
        return EntitlementRehydrator(fetch=lambda user_id: fetch_from_commerce(user_id, transport=transport),
                                     cooldown_seconds=30, monotonic=lambda: self.tick)

    async def reserve(self, rehydrator, rid="r1", user_id="u1"):
        from app.billing.credits import CreditService

        async with self.sessions() as db:
            return await CreditService(db, clock=lambda: NOW, rehydrator=rehydrator).reserve(user_id, rid, 60)

    async def stale_reserve(self, rehydrator, rid="r1"):
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.reserve(rehydrator, rid)
        self.assertEqual((raised.exception.status, raised.exception.code), (503, "ENTITLEMENT_PROJECTION_STALE"))

    async def stored(self, user_id="u1"):
        from app.billing.entities import UserEntitlement, UserFeature

        async with self.sessions() as db:
            entitlement = await db.get(UserEntitlement, user_id)
            feature = await db.get(UserFeature, (user_id, "assistant.credits"))
            return entitlement, feature

    async def test_missing_projection_is_fetched_and_the_turn_is_held(self):
        rehydrator = self.commerce(commerce_answer("u1", 350, version=3))
        self.assertEqual((await self.reserve(rehydrator)).amount, 60)

        request = self.requests[0]
        self.assertEqual(request.url.path, "/internal/entitlements/users/u1")
        self.assertEqual(request.headers["Authorization"], "Bearer svc-token")
        self.assertEqual(self.audiences, ["cinx-commerce-internal"])
        entitlement, feature = await self.stored()
        self.assertEqual((entitlement.entitlement_version, feature.quota_limit), (3, 350))
        # the projection is now fresh, so the next turn does not ask again
        await self.reserve(rehydrator, "r2")
        self.assertEqual(len(self.requests), 1)

    async def test_usage_rehydrates_too(self):
        from app.billing.credits import CreditService

        rehydrator = self.commerce(commerce_answer("u1", 350))
        async with self.sessions() as db:
            usage = await CreditService(db, clock=lambda: NOW, rehydrator=rehydrator).remaining("u1")
        self.assertEqual((usage["limit"], usage["used"]), (350, 0))

    async def test_commerce_down_or_404_keeps_the_503(self):
        for answer in (httpx.ConnectError("refused"), 404, 503, {"success": True, "data": None}):
            with self.subTest(answer=answer):
                await self.stale_reserve(self.commerce(answer))
        entitlement, _ = await self.stored()
        self.assertIsNone(entitlement)

    async def test_commerce_is_asked_once_per_cooldown(self):
        rehydrator = self.commerce(503, commerce_answer("u1", 350))
        await self.stale_reserve(rehydrator, "r1")
        await self.stale_reserve(rehydrator, "r2")
        self.assertEqual(len(self.requests), 1)
        self.tick += 31
        await self.reserve(rehydrator, "r3")
        self.assertEqual(len(self.requests), 2)

    async def test_user_without_a_plan_is_refused_and_not_asked_again_while_the_answer_holds(self):
        from app.core.problem import ProblemDetailException

        nothing = commerce_answer("u1", version=0, status="INACTIVE", reconcile_by="2026-10-08T12:05:00Z")
        nothing["data"]["features"] = []
        rehydrator = self.commerce(nothing)
        for rid in ("r1", "r2"):
            self.tick += 60  # past the cooldown: only the stored lease keeps commerce out
            with self.assertRaises(ProblemDetailException) as raised:
                await self.reserve(rehydrator, rid)
            self.assertEqual(raised.exception.code, "FEATURE_NOT_ENTITLED")
        self.assertEqual(len(self.requests), 1)
        # stored although the refused reservation rolled its own session back
        self.assertEqual((await self.stored())[0].access_status, "INACTIVE")

    async def test_older_version_from_commerce_does_not_overwrite_newer(self):
        await support.grant_credits(self.sessions, "u1", 500, version=5, reconcile_by=EXPIRED)
        await self.stale_reserve(self.commerce(commerce_answer("u1", 350, version=4)))
        entitlement, feature = await self.stored()
        self.assertEqual((entitlement.entitlement_version, feature.quota_limit), (5, 500))

    async def test_same_version_with_same_content_extends_the_lease(self):
        await support.grant_credits(self.sessions, "u1", 350, version=2, reconcile_by=EXPIRED)
        rehydrator = self.commerce(commerce_answer("u1", 350, version=2, reconcile_by="2026-10-08T12:05:00Z"))
        self.assertEqual((await self.reserve(rehydrator)).amount, 60)
        entitlement, _ = await self.stored()
        self.assertEqual(entitlement.reconcile_by.replace(tzinfo=timezone.utc),
                         datetime(2026, 10, 8, 12, 5, tzinfo=timezone.utc))

    async def test_same_version_with_other_content_is_kept_and_refused(self):
        await support.grant_credits(self.sessions, "u1", 350, version=2, reconcile_by=EXPIRED)
        with self.assertLogs("app.billing.projection", "WARNING"):
            await self.stale_reserve(self.commerce(commerce_answer("u1", 999, version=2)))
        entitlement, feature = await self.stored()
        self.assertEqual((feature.quota_limit, entitlement.reconcile_by.replace(tzinfo=timezone.utc)),
                         (350, datetime(2026, 10, 8, 11, 59, 59, tzinfo=timezone.utc)))

    async def test_newer_version_from_commerce_replaces_an_expired_projection(self):
        await support.grant_credits(self.sessions, "u1", 350, version=2, reconcile_by=EXPIRED)
        self.assertEqual((await self.reserve(self.commerce(commerce_answer("u1", 1000, version=3)))).amount, 60)
        entitlement, feature = await self.stored()
        self.assertEqual((entitlement.entitlement_version, feature.quota_limit), (3, 1000))

    async def test_snapshot_of_another_user_is_not_applied(self):
        await self.stale_reserve(self.commerce(commerce_answer("someone-else", 350)))
        self.assertIsNone((await self.stored("someone-else"))[0])


if __name__ == "__main__":
    unittest.main()
