from unittest import mock

from pydantic_ai.exceptions import ModelHTTPError
from pydantic_ai.models.function import FunctionModel
from sqlalchemy import select

from tests import support
from tests.test_chat import ChatTestBase


def refusing(status: int, body: dict) -> FunctionModel:
    """A model whose provider answers every call with an HTTP error."""
    async def stream(messages, info):
        raise ModelHTTPError(status, "model-x", body)
        yield ""  # pragma: no cover - makes this an async generator

    def answer(messages, info):
        raise ModelHTTPError(status, "model-x", body)

    return FunctionModel(answer, stream_function=stream)


class ChatOnChosenModelTest(ChatTestBase):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        await support.model_entry(self.sessions)
        self.own_model, self.own_seen = support.scripted_model(["From your own key."])

    def service(self, steps, own_model=None):
        from app.models.service import ModelCatalog
        from app.models.vault import Vault

        service = super().service(steps)
        service.catalog = lambda db: ModelCatalog(db, Vault(support.VAULT_KEY))
        service.compactor.model_resolver = service.model_resolver
        chosen = own_model or self.own_model
        patcher = mock.patch("app.models.service.build", lambda *args, **kwargs: chosen)
        patcher.start()
        self.addCleanup(patcher.stop)
        return service

    async def turn(self, service, message="hi", key="k1", session_id=None, caller=None, model=None):
        from app.sessions.chat import ChatRequest

        caller = caller or self.learner
        async with self.sessions() as db:
            prepared = await service.prepare(db, caller, ChatRequest(message=message, sessionId=session_id, model=model), key)
        return prepared, [event async for event in service.stream(caller, prepared)]

    async def reservations(self):
        from app.billing.entities import CreditReservation

        async with self.sessions() as db:
            return list((await db.scalars(select(CreditReservation))).all())

    # TC-MODEL-03-01
    # TC-MODEL-04-02
    async def test_a_turn_on_the_users_own_key_holds_and_charges_no_credits(self):
        from app.sessions.entities import AgentTurn

        await support.own_key(self.sessions)
        service = self.service(["From the platform."])
        prepared, events = await self.turn(service, model="own:e1")
        session, done = events[0]["data"], events[-1]["data"]
        self.assertEqual(session["model"], {"ref": "own:e1", "label": "Model X", "source": "own_key"})
        self.assertEqual((done["answer"], done["credits"], done["billing"]), ("From your own key.", 0, "own_key"))
        self.assertIsNone(prepared.reservation_id)
        self.assertEqual(await self.reservations(), [])
        self.assertEqual(self.seen, [], "the platform's model must not be called")
        async with self.sessions() as db:
            turn = await db.get(AgentTurn, prepared.turn_id)
        self.assertEqual((turn.credits_charged, turn.model), (0, "model-x"))

    async def test_the_pick_stays_for_the_conversation_and_becomes_the_default(self):
        from app.models.service import ModelCatalog
        from app.sessions.entities import AgentSession

        await support.own_key(self.sessions)
        self.own_model, _ = support.scripted_model(["one", "two", "three"])
        service = self.service([])
        first, _ = await self.turn(service, model="own:e1")
        _, again = await self.turn(service, key="k2", session_id=first.session_id)
        self.assertEqual(again[0]["data"]["model"]["ref"], "own:e1")
        # a new conversation starts on the last pick
        _, fresh = await self.turn(service, key="k3")
        self.assertEqual(fresh[0]["data"]["model"]["ref"], "own:e1")
        async with self.sessions() as db:
            self.assertEqual((await db.get(AgentSession, first.session_id)).model_ref, "own:e1")
            self.assertEqual(await ModelCatalog(db).preference("u1"), "own:e1")

    async def test_no_credit_entitlement_is_needed_on_the_users_own_key(self):
        from app.governance.service import GovernanceService

        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u9", 1)
        await support.own_key(self.sessions, user_id="u9")
        service = self.service([])
        _, events = await self.turn(service, caller=support.user("u9"), model="own:e1")
        self.assertEqual(events[-1]["event"], "done")

    # TC-MODEL-05-01
    async def test_a_refused_key_ends_the_turn_and_never_falls_back_to_the_platform(self):
        from app.models.entities import UserModelKey

        await support.own_key(self.sessions)
        body = {"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}
        service = self.service(["From the platform."], own_model=refusing(401, body))
        with self.assertLogs("app.sessions.chat", level="WARNING"):
            _, events = await self.turn(service, model="own:e1")
        error = events[-1]
        self.assertEqual((error["event"], error["data"]["code"], error["data"]["status"]), ("error", "MODEL_KEY_INVALID", 409))
        self.assertIn("invalid x-api-key", error["data"]["detail"])
        self.assertEqual(self.seen, [])
        self.assertEqual(await self.reservations(), [])
        async with self.sessions() as db:
            self.assertEqual((await db.scalars(select(UserModelKey))).one().status, "INVALID")
        # the next message is stopped before any model runs, until the key is replaced
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.turn(service, key="k2")
        self.assertEqual(raised.exception.code, "MODEL_KEY_INVALID")

    # TC-MODEL-05-02
    async def test_an_account_out_of_funds_is_told_apart_from_a_bad_key(self):
        from app.models.entities import UserModelKey

        await support.own_key(self.sessions)
        body = {"error": {"type": "insufficient_quota", "code": "credit_balance_exhausted", "message": "no prepaid credits"}}
        service = self.service([], own_model=refusing(429, body))
        with self.assertLogs("app.sessions.chat", level="WARNING"):
            _, events = await self.turn(service, model="own:e1")
        self.assertEqual((events[-1]["data"]["code"], events[-1]["data"]["status"]), ("MODEL_KEY_LIMIT", 429))
        async with self.sessions() as db:
            self.assertEqual((await db.scalars(select(UserModelKey))).one().status, "VALID")

    # TC-MODEL-03-02
    async def test_a_model_that_is_gone_runs_on_auto_and_says_so_once(self):
        from app.models.entities import UserModelKey

        await support.own_key(self.sessions)
        self.own_model, _ = support.scripted_model(["one"])
        service = self.service(["From the platform.", "Again."])
        first, _ = await self.turn(service, model="own:e1")
        async with self.sessions() as db:
            await db.delete((await db.scalars(select(UserModelKey))).one())
            await db.commit()
        _, events = await self.turn(service, key="k2", session_id=first.session_id)
        self.assertEqual(events[0]["data"]["model"], {"ref": "auto", "label": None, "source": "credits", "fellBack": True})
        self.assertEqual((events[-1]["data"]["answer"], events[-1]["data"]["billing"]), ("From the platform.", "credits"))
        _, later = await self.turn(service, key="k3", session_id=first.session_id)
        self.assertNotIn("fellBack", later[0]["data"]["model"])

    async def test_a_platform_model_is_charged_by_its_own_weights(self):
        await support.model_entry(self.sessions, kind="openai", entry_id="e2", model_name="big", label="Big", platform=True,
                                  own_key=False, provider_key="sk-platform-0000000000000000")
        service = self.service([])
        _, events = await self.turn(service, model="platform:e2")
        done = events[-1]["data"]
        self.assertEqual(done["billing"], "credits")
        self.assertGreaterEqual(done["credits"], 1)
        self.assertEqual(done["context"]["limit"], 500_000)
        held = await self.reservations()
        self.assertEqual(len(held), 1)

    async def test_the_key_never_reaches_events_or_logs(self):
        from app.sessions.entities import AgentTurn

        secret = "sk-ant-leak-000000000000000000abcd"
        await support.own_key(self.sessions, secret=secret)
        body = {"error": {"message": f"Incorrect API key provided: {secret}"}}
        service = self.service([], own_model=refusing(401, body))
        with self.assertLogs("app.sessions.chat", level="WARNING") as logs:
            prepared, events = await self.turn(service, model="own:e1")
        self.assertNotIn(secret, "\n".join(logs.output))
        self.assertNotIn(secret, str(events))
        async with self.sessions() as db:
            turn = await db.get(AgentTurn, prepared.turn_id)
        self.assertNotIn(secret, str(turn.events) + str(turn.error_code))
