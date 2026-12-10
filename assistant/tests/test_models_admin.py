import unittest
from unittest import mock

from pydantic_ai.exceptions import ModelHTTPError
from pydantic_ai.models.function import FunctionModel

from tests import support


class CatalogAdminTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.models.service import ModelCatalog
        from app.models.vault import Vault

        self.sessions = await support.memory_store(self)
        self.catalog = lambda db: ModelCatalog(db, Vault(support.VAULT_KEY))

    async def refused(self, action) -> tuple[int, str]:
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await action
        return raised.exception.status, raised.exception.code

    async def test_a_providers_key_is_sealed_and_only_its_last_four_are_shown(self):
        from app.api.models_admin import provider_view

        async with self.sessions() as db:
            row = await self.catalog(db).save_provider("admin", None, kind="anthropic", label="Claude",
                                                       api_key="sk-ant-platform-0000000000wxyz")
        shown = provider_view(row)
        self.assertEqual((shown["hasKey"], shown["keyLast4"]), (True, "wxyz"))
        self.assertNotIn("sk-ant-platform", str(shown) + row.key_cipher)

    async def test_a_first_party_provider_exists_once(self):
        async with self.sessions() as db:
            await self.catalog(db).save_provider("admin", None, kind="openai", label="OpenAI")
            self.assertEqual(await self.refused(self.catalog(db).save_provider("admin", None, kind="openai", label="Again")),
                             (409, "CONFLICT"))

    async def test_an_openai_compatible_server_needs_its_address(self):
        async with self.sessions() as db:
            self.assertEqual(await self.refused(self.catalog(db).save_provider("admin", None, kind="openai_compatible", label="vLLM")),
                             (422, "VALIDATION_FAILED"))
            row = await self.catalog(db).save_provider("admin", None, kind="openai_compatible", label="vLLM",
                                                       base_url="http://llm:8000/v1/")
        self.assertEqual(row.base_url, "http://llm:8000/v1")

    async def test_one_entry_serves_a_tier_and_taking_it_over_releases_the_other(self):
        from app.models.entities import ModelEntry

        await support.model_entry(self.sessions, kind="openai_compatible", provider_id="p1", entry_id="a", model_name="a",
                                  platform=True, own_key=False, tier="default", base_url="http://llm/v1")
        await support.model_entry(self.sessions, kind="openai_compatible", provider_id="p1", entry_id="b", model_name="b",
                                  platform=True, own_key=False, base_url="http://llm/v1")
        async with self.sessions() as db:
            await self.catalog(db).save_entry("admin", "b", {"serves_tier": "default"})
            self.assertIsNone((await db.get(ModelEntry, "a")).serves_tier)
            self.assertEqual((await db.get(ModelEntry, "b")).serves_tier, "default")

    async def test_a_model_serving_auto_cannot_be_switched_off_or_deleted(self):
        await support.model_entry(self.sessions, kind="openai_compatible", provider_id="p1", entry_id="a", model_name="a",
                                  platform=True, own_key=False, tier="fast", base_url="http://llm/v1")
        async with self.sessions() as db:
            catalog = self.catalog(db)
            self.assertEqual(await self.refused(catalog.save_entry("admin", "a", {"platform_enabled": False})), (409, "MODEL_SERVES_TIER"))
        async with self.sessions() as db:
            catalog = self.catalog(db)
            self.assertEqual(await self.refused(catalog.delete_entry("a")), (409, "MODEL_SERVES_TIER"))
            self.assertEqual(await self.refused(catalog.save_provider("admin", "p1", enabled=False)), (409, "MODEL_SERVES_TIER"))
            self.assertEqual(await self.refused(catalog.delete_provider("p1")), (409, "MODEL_SERVES_TIER"))
            # released from the tier, it can go
            await catalog.save_entry("admin", "a", {"serves_tier": None})
            await catalog.delete_provider("p1")
            self.assertEqual(await catalog.entries(), [])

    async def test_only_first_party_models_run_on_a_users_key(self):
        await support.model_entry(self.sessions, kind="openai_compatible", provider_id="p1", entry_id="a", model_name="a",
                                  platform=True, own_key=False, base_url="http://llm/v1")
        async with self.sessions() as db:
            self.assertEqual(await self.refused(self.catalog(db).save_entry("admin", "a", {"own_key_enabled": True})),
                             (422, "VALIDATION_FAILED"))

    async def test_a_named_null_clears_an_optional_setting(self):
        await support.model_entry(self.sessions, thinking="high")
        async with self.sessions() as db:
            entry = await self.catalog(db).save_entry("admin", "e1", {"thinking": None, "label": None})
        self.assertIsNone(entry.thinking)
        self.assertEqual(entry.label, "Model X")

    async def test_the_same_model_is_listed_once_per_provider(self):
        await support.model_entry(self.sessions)
        async with self.sessions() as db:
            self.assertEqual(await self.refused(self.catalog(db).save_entry(
                "admin", None, {"provider_id": "anthropic", "model_name": "model-x"})), (409, "CONFLICT"))

    async def test_probing_a_first_party_model_needs_the_providers_key(self):
        await support.model_entry(self.sessions)
        async with self.sessions() as db:
            self.assertEqual(await self.refused(self.catalog(db).for_probe("e1")), (409, "MODEL_PROVIDER_KEY_MISSING"))


class ProbeTest(unittest.IsolatedAsyncioTestCase):
    def resolved(self, model):
        from app.models.service import CREDITS, Choice, Resolved

        return Resolved(model, None, "model-x", Choice("platform:e1", "Model X", CREDITS))

    @staticmethod
    def answering(*steps) -> FunctionModel:
        """A non-streamed model: each step is a text answer or a tool name to call."""
        from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart

        remaining = list(steps)

        def answer(messages, info):
            step = remaining.pop(0)
            part = ToolCallPart(step[0], {}, tool_call_id="c1") if isinstance(step, tuple) else TextPart(step)
            return ModelResponse(parts=[part])

        return FunctionModel(answer)

    async def test_a_model_that_calls_the_tool_passes(self):
        from app.models.probe import probe_model

        result = await probe_model(self.resolved(self.answering(("ping",), "OK")))
        self.assertTrue(result["ok"], result)
        self.assertIn("seconds", result)

    async def test_a_model_that_answers_without_the_tool_fails(self):
        from app.models.probe import probe_model

        result = await probe_model(self.resolved(self.answering("OK")))
        self.assertEqual(result["ok"], False)
        self.assertIn("tool", result["reason"])

    async def test_a_providers_refusal_is_reported_without_the_key(self):
        from app.models.probe import probe_model

        def answer(messages, info):
            raise ModelHTTPError(401, "model-x", {"error": {"message": "Incorrect API key provided: sk-live-000000000000000000zz"}})

        result = await probe_model(self.resolved(FunctionModel(answer)))
        self.assertEqual(result["ok"], False)
        self.assertNotIn("sk-live-000000000000000000zz", result["reason"])

    async def test_a_private_address_is_refused_unless_the_deployment_allows_it(self):
        from app.core.config import settings
        from app.core.problem import ProblemDetailException
        from app.models.probe import refuse_private

        for address in ("http://127.0.0.1:11434/v1", "http://10.0.0.5/v1", "ftp://example.com", "not a url"):
            with self.assertRaises(ProblemDetailException, msg=address) as raised:
                refuse_private(address)
            self.assertEqual(raised.exception.code, "MODEL_ENDPOINT_REFUSED")
        with mock.patch.object(settings, "MODEL_ALLOW_PRIVATE_ENDPOINTS", True):
            refuse_private("http://127.0.0.1:11434/v1")

    async def test_writes_need_the_permission_and_mfa(self):
        from app.api.models_admin import MANAGE, admin, writer
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            admin(support.user("u1"))
        self.assertEqual(raised.exception.status, 403)
        reader = support.user("a1", permissions=frozenset({MANAGE}))
        self.assertEqual(admin(reader).user_id, "a1")
        with self.assertRaises(ProblemDetailException) as raised:
            writer(reader)
        self.assertEqual(raised.exception.code, "MFA_STEP_UP_REQUIRED")
        self.assertEqual(writer(support.user("a1", permissions=frozenset({MANAGE}), mfa=True)).user_id, "a1")
