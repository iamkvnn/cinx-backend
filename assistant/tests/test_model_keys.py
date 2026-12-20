import unittest
from unittest import mock

import httpx
from sqlalchemy import select

from tests import support


class KeyServiceTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.requests: list[httpx.Request] = []

    def keys(self, db, status=200, body=None, fail=False):
        from app.models.keys import KeyService
        from app.models.vault import Vault

        def handler(request):
            self.requests.append(request)
            if fail:
                raise httpx.ConnectError("down")
            return httpx.Response(status, json=body or {"data": []})

        return KeyService(db, Vault(support.VAULT_KEY), httpx.MockTransport(handler))

    async def stored(self):
        from app.models.entities import UserModelKey

        async with self.sessions() as db:
            return list((await db.scalars(select(UserModelKey))).all())

    # TC-MODEL-04-01
    async def test_a_key_the_provider_accepts_is_stored_sealed_and_never_returned(self):
        secret = "sk-ant-api03-aaaaaaaaaaaaaaaaaaaawxyz"
        async with self.sessions() as db:
            saved = await self.keys(db).save("u1", "anthropic", f"  {secret} ")
        self.assertEqual({k: saved[k] for k in ("provider", "connected", "last4", "status")},
                         {"provider": "anthropic", "connected": True, "last4": "wxyz", "status": "VALID"})
        self.assertNotIn(secret, str(saved))
        [row] = await self.stored()
        self.assertNotIn(secret, row.key_cipher)
        # the probe went to the provider's own host, with the key in a header
        [request] = self.requests
        self.assertEqual((request.url.host, request.url.path), ("api.anthropic.com", "/v1/models"))
        self.assertEqual(request.headers["x-api-key"], secret)
        self.assertNotIn(secret, str(request.url))

    async def test_each_provider_is_probed_on_its_own_fixed_address(self):
        async with self.sessions() as db:
            await self.keys(db).save("u1", "openai", "sk-proj-000000000000000000")
            await self.keys(db).save("u1", "google", "AIzaTEST0000000000000000000000000000000")
        openai, google = self.requests
        self.assertEqual((openai.url.host, openai.headers["authorization"]), ("api.openai.com", "Bearer sk-proj-000000000000000000"))
        self.assertEqual((google.url.host, google.headers["x-goog-api-key"]),
                         ("generativelanguage.googleapis.com", "AIzaTEST0000000000000000000000000000000"))
        self.assertNotIn("AIza", str(google.url))

    async def test_a_refused_key_is_not_stored(self):
        from app.core.problem import ProblemDetailException

        body = {"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await self.keys(db, 401, body).save("u1", "anthropic", "sk-ant-wrong-0000000000")
        self.assertEqual((raised.exception.status, raised.exception.code), (422, "MODEL_KEY_REFUSED"))
        self.assertIn("invalid x-api-key", raised.exception.detail)
        self.assertEqual(await self.stored(), [])

    async def test_an_unreachable_provider_stores_nothing_and_may_be_retried(self):
        from app.core.problem import ProblemDetailException

        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await self.keys(db, fail=True).save("u1", "openai", "sk-proj-000000000000000000")
        self.assertEqual((raised.exception.status, raised.exception.code, raised.exception.retryable),
                         (503, "MODEL_PROVIDER_UNREACHABLE", True))
        self.assertEqual(await self.stored(), [])

    async def test_replacing_a_key_keeps_one_row_and_clears_the_invalid_mark(self):
        await support.own_key(self.sessions, status="INVALID")
        async with self.sessions() as db:
            saved = await self.keys(db).save("u1", "anthropic", "sk-ant-api03-bbbbbbbbbbbbbbbbbbbb9999")
        self.assertEqual((saved["status"], saved["last4"]), ("VALID", "9999"))
        self.assertEqual(len(await self.stored()), 1)

    async def test_the_listing_always_names_the_three_providers(self):
        await support.own_key(self.sessions, kind="openai", secret="sk-proj-0000000000000000abcd")
        async with self.sessions() as db:
            listing = await self.keys(db).listing("u1")
        self.assertTrue(listing["available"])
        self.assertEqual([(item["provider"], item["connected"]) for item in listing["items"]],
                         [("anthropic", False), ("openai", True), ("google", False)])
        self.assertEqual(listing["items"][1]["last4"], "abcd")

    # TC-MODEL-04-03
    async def test_deleting_removes_the_row_and_its_models(self):
        from app.models.service import ModelCatalog

        await support.model_entry(self.sessions)
        await support.own_key(self.sessions)
        async with self.sessions() as db:
            await self.keys(db).delete("u1", "anthropic")
            self.assertEqual([item["ref"] for item in await ModelCatalog(db).available("u1")], ["auto"])
        self.assertEqual(await self.stored(), [])

    async def test_only_the_three_providers_take_a_key(self):
        from app.core.problem import ProblemDetailException

        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await self.keys(db).save("u1", "openai_compatible", "sk-000000000000")
        self.assertEqual(raised.exception.status, 404)
        self.assertEqual(self.requests, [])

    async def test_without_a_vault_key_the_provider_is_never_called(self):
        from app.core.problem import ProblemDetailException
        from app.models.keys import KeyService
        from app.models.vault import Vault

        async with self.sessions() as db:
            service = self.keys(db)
            service.vault = Vault("")
            with self.assertRaises(ProblemDetailException) as raised:
                await service.save("u1", "openai", "sk-proj-000000000000000000")
            self.assertFalse((await KeyService(db, Vault("")).listing("u1"))["available"])
        self.assertEqual(raised.exception.code, "MODEL_KEYS_UNAVAILABLE")
        self.assertEqual(self.requests, [])


class ModelRoutesTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_caller_without_the_assistant_is_refused(self):
        from app.api.models import assistant_user
        from app.core.problem import ProblemDetailException

        self.assertEqual(assistant_user(support.user("u1")).user_id, "u1")
        with self.assertRaises(ProblemDetailException) as raised:
            assistant_user(support.user("u2", permissions=frozenset({"learning.course.read"})))
        self.assertEqual(raised.exception.status, 403)

    async def test_the_selection_is_auto_when_the_last_pick_is_gone(self):
        from app.api.models import models
        from app.core.config import settings
        from app.models.service import ModelCatalog

        sessions = await support.memory_store(self)
        await support.model_entry(sessions)
        async with sessions() as db:
            await ModelCatalog(db).remember("u1", "own:e1")
            await db.commit()
            with mock.patch.object(settings, "ASSISTANT_VAULT_KEY", support.VAULT_KEY):
                body = await models(db, support.user("u1"))
        self.assertEqual((body["selected"], body["keysAvailable"], [item["ref"] for item in body["items"]]),
                         ("auto", True, ["auto"]))
