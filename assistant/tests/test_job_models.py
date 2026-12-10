from unittest import mock

from sqlalchemy import select

from app.core.config import settings
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.service import produce_first_draft
from tests import support
from tests.test_chat_models import refusing
from tests.test_lesson_drafts import LessonDraftTest, found, script, writer


class DraftOnChosenModelTest(LessonDraftTest):
    """The first-draft job writes on the model its conversation ran on, for the course owner (o1)."""

    async def asyncSetUp(self):
        await super().asyncSetUp()
        await support.model_entry(self.sessions)
        vault = mock.patch.object(settings, "ASSISTANT_VAULT_KEY", support.VAULT_KEY)
        vault.start()
        self.addCleanup(vault.stop)

    async def drafted_on(self, ref: str, own_model, platform_model=None) -> tuple[str, LessonDraft]:
        draft = await self.create()
        async with self.sessions() as db:
            (await db.get(LessonDraft, draft.id)).model_ref = ref
            await db.commit()
        platform_model = platform_model or writer(script())[0]
        with mock.patch("app.models.service.build", lambda *args, **kwargs: own_model):
            outcome = await produce_first_draft(self.sessions, draft.id, lambda: platform_model, await found([]))
        return outcome, await self.row(draft.id)

    async def reservations(self):
        from app.billing.entities import CreditReservation

        async with self.sessions() as db:
            return list((await db.scalars(select(CreditReservation))).all())

    async def test_a_draft_on_the_owners_key_holds_and_charges_nothing(self):
        await support.own_key(self.sessions, user_id="o1")
        own, seen = writer(script())
        outcome, draft = await self.drafted_on("own:e1", own)
        self.assertEqual((outcome, draft.status, draft.credits, draft.model), ("open", "OPEN", 0, "model-x"))
        self.assertEqual(await self.reservations(), [])
        # one call per scene
        self.assertEqual(len(seen), 3)

    async def test_a_refused_key_fails_the_draft_with_the_reason_and_spends_no_credits(self):
        from app.models.entities import UserModelKey

        await support.own_key(self.sessions, user_id="o1")
        body = {"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}
        platform, platform_seen = writer(script())
        outcome, draft = await self.drafted_on("own:e1", refusing(401, body), platform)
        self.assertEqual((outcome, draft.status, draft.error), ("failed", "FAILED", "MODEL_KEY_INVALID"))
        self.assertIn("invalid x-api-key", draft.reason)
        self.assertEqual(platform_seen, [], "the platform's model must not write the draft instead")
        self.assertEqual(await self.reservations(), [])
        async with self.sessions() as db:
            self.assertEqual((await db.scalars(select(UserModelKey))).one().status, "INVALID")

    async def test_a_key_the_owner_removed_falls_back_to_auto_and_is_charged(self):
        own, own_seen = writer(script())
        outcome, draft = await self.drafted_on("own:e1", own)
        self.assertEqual((outcome, draft.status), ("open", "OPEN"))
        self.assertEqual(own_seen, [])
        self.assertGreaterEqual(draft.credits, 1)
        self.assertEqual(len(await self.reservations()), 1)


class JobHoldTest(LessonDraftTest):
    async def test_a_hold_on_credits_reserves_and_settles_by_the_entrys_weights(self):
        from pydantic_ai import RunUsage

        from app.billing.credits import CreditService, TokenWeights
        from app.models.jobs import JobHold
        from app.models.service import CREDITS, Choice, Resolved

        resolved = Resolved(None, None, "model-x", Choice("platform:e1", "X", CREDITS), weights=TokenWeights(10.0, 10.0))
        async with self.sessions() as db:
            hold = JobHold(CreditService(db), resolved)
            from datetime import timedelta

            await hold.reserve("o1", 60, timedelta(seconds=60))
            charged = await hold.settle(RunUsage(input_tokens=1000, output_tokens=1000))
        self.assertEqual(charged, 20)
