import json
import unittest

from tests import support


class ResolveTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.fallback_model, _ = support.scripted_model(["hi"])
        self.built: list[tuple] = []

    async def resolve(self, ref, tier=None, user_id="u1"):
        from unittest import mock

        from app.llm.gateway import ModelTier
        from app.models.service import ModelCatalog
        from app.models.vault import Vault

        def fake_build(kind, name, key, base_url=None, http_client=None, thinking=None):
            self.built.append((kind, name, key, base_url, thinking))
            return self.fallback_model

        async with self.sessions() as db:
            with mock.patch("app.models.service.build", fake_build):
                return await ModelCatalog(db, Vault(support.VAULT_KEY)).resolve(
                    user_id, ref, tier or ModelTier.DEFAULT, lambda _tier: self.fallback_model)

    # TC-MODEL-01-02
    async def test_an_empty_catalog_runs_on_the_configured_models(self):
        resolved = await self.resolve(None)
        self.assertIs(resolved.model, self.fallback_model)
        self.assertIsNone(resolved.settings)
        self.assertEqual((resolved.choice.ref, resolved.choice.billing, resolved.choice.fell_back), ("auto", "credits", False))
        self.assertEqual(self.built, [])

    async def test_auto_uses_the_entry_assigned_to_the_tier(self):
        from app.llm.gateway import ModelTier

        await support.model_entry(self.sessions, kind="openai_compatible", provider_id="p1", entry_id="e1", model_name="qwen",
                                  platform=True, own_key=False, tier="fast", base_url="http://llm:8000/v1", thinking="off")
        fast = await self.resolve("auto", ModelTier.FAST)
        self.assertEqual(self.built, [("openai_compatible", "qwen", None, "http://llm:8000/v1", "off")])
        self.assertEqual((fast.name, fast.weights.input, fast.weights.output, fast.context_window), ("qwen", 2.0, 8.0, 500_000))
        self.assertEqual(fast.settings["openai_reasoning_effort"], "none")
        self.assertEqual(fast.settings["temperature"], 0.2)
        # the other tier has no entry: the configured model
        self.assertIsNone((await self.resolve("auto", ModelTier.DEFAULT)).settings)

    async def test_a_platform_model_runs_on_the_platforms_key_and_costs_credits(self):
        await support.model_entry(self.sessions, platform=True, provider_key="sk-ant-platform-00000000wxyz")
        resolved = await self.resolve("platform:e1")
        self.assertEqual(self.built[0][:3], ("anthropic", "model-x", "sk-ant-platform-00000000wxyz"))
        self.assertEqual((resolved.choice.billing, resolved.choice.label), ("credits", "Model X"))
        self.assertNotIn("temperature", resolved.settings)

    async def test_a_platform_model_without_the_providers_key_falls_back_to_auto(self):
        await support.model_entry(self.sessions, platform=True)
        resolved = await self.resolve("platform:e1")
        self.assertEqual((resolved.choice.ref, resolved.choice.fell_back), ("auto", True))
        self.assertIs(resolved.model, self.fallback_model)

    async def test_an_own_key_model_runs_on_the_users_key_and_costs_nothing(self):
        await support.model_entry(self.sessions)
        await support.own_key(self.sessions, secret="sk-ant-user-000000000000abcd")
        resolved = await self.resolve("own:e1")
        self.assertEqual(self.built[0][:3], ("anthropic", "model-x", "sk-ant-user-000000000000abcd"))
        self.assertTrue(resolved.own_key)
        self.assertIsNotNone(resolved.key_id)

    async def test_another_users_key_is_never_used(self):
        await support.model_entry(self.sessions)
        await support.own_key(self.sessions, user_id="u2")
        resolved = await self.resolve("own:e1", user_id="u1")
        self.assertEqual((resolved.choice.ref, resolved.choice.fell_back, resolved.own_key), ("auto", True, False))
        self.assertEqual(self.built, [])

    async def test_a_key_marked_invalid_stops_the_turn_instead_of_spending_credits(self):
        from app.core.problem import ProblemDetailException

        await support.model_entry(self.sessions)
        await support.own_key(self.sessions, status="INVALID")
        with self.assertRaises(ProblemDetailException) as raised:
            await self.resolve("own:e1")
        self.assertEqual((raised.exception.status, raised.exception.code), (409, "MODEL_KEY_INVALID"))

    async def test_a_malformed_reference_is_refused(self):
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.resolve("mine:e1")
        self.assertEqual(raised.exception.code, "MODEL_UNKNOWN")

    async def test_the_users_list_offers_own_key_models_only_with_a_working_key(self):
        from app.models.service import ModelCatalog

        await support.model_entry(self.sessions, platform=True, provider_key="sk-ant-platform-00000000wxyz")
        async with self.sessions() as db:
            before = await ModelCatalog(db).available("u1")
        await support.own_key(self.sessions)
        async with self.sessions() as db:
            after = await ModelCatalog(db).available("u1")
        self.assertEqual([item["ref"] for item in before], ["auto", "platform:e1"])
        self.assertEqual([item["ref"] for item in after], ["auto", "platform:e1", "own:e1"])
        self.assertEqual(after[1]["weights"], {"input": 2.0, "output": 8.0})
        self.assertNotIn("weights", after[2])


def _sse(events) -> str:
    return "".join(f"event: {event['type']}\ndata: {json.dumps(event)}\n\n" for event in events)


class ProviderClassesTest(unittest.IsolatedAsyncioTestCase):
    """Each first-party class runs one tool-calling turn against a scripted transport, with the key in a header only."""

    async def run_on(self, kind, name, key, handler):
        import httpx2
        from pydantic_ai import Agent

        from app.llm.gateway import build

        self.requests: list = []

        def recording(request):
            self.requests.append(request)
            return handler(json.loads(request.content))

        model = build(kind, name, key, http_client=httpx2.AsyncClient(transport=httpx2.MockTransport(recording)))
        agent = Agent(model, output_type=str)

        @agent.tool_plain
        def ping() -> str:
            return "pong"

        result = await agent.run("ping")
        self.assertEqual(result.output, "OK")
        self.assertEqual(len(self.requests), 2)
        for request in self.requests:
            # spans and access logs record the URL: the key must never be part of it
            self.assertNotIn(key, str(request.url))
        return self.requests[0]

    async def test_anthropic(self):
        import httpx2

        def handler(body):
            done = any(isinstance(m.get("content"), list) and any(c.get("type") == "tool_result" for c in m["content"])
                       for m in body["messages"])
            start = {"type": "message_start", "message": {
                "id": "msg_1", "type": "message", "role": "assistant", "model": body["model"], "content": [],
                "stop_reason": None, "stop_sequence": None, "usage": {"input_tokens": 10, "output_tokens": 0}}}
            if done:
                block = [{"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}},
                         {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "OK"}}]
            else:
                block = [{"type": "content_block_start", "index": 0,
                          "content_block": {"type": "tool_use", "id": "tu_1", "name": "ping", "input": {}}},
                         {"type": "content_block_delta", "index": 0, "delta": {"type": "input_json_delta", "partial_json": "{}"}}]
            end = [{"type": "content_block_stop", "index": 0},
                   {"type": "message_delta", "delta": {"stop_reason": "end_turn" if done else "tool_use", "stop_sequence": None},
                    "usage": {"output_tokens": 5}},
                   {"type": "message_stop"}]
            return httpx2.Response(200, headers={"content-type": "text/event-stream"}, content=_sse([start, *block, *end]))

        first = await self.run_on("anthropic", "claude-sonnet-5-5", "sk-ant-test-0000000000000000", handler)
        # in a header either way: the 2.x SDK sends a bearer token, 1.x sent x-api-key
        sent = first.headers.get("x-api-key") or first.headers.get("authorization", "").removeprefix("Bearer ")
        self.assertEqual(sent, "sk-ant-test-0000000000000000")
        self.assertEqual(first.url.host, "api.anthropic.com")

    async def test_openai_on_the_responses_api(self):
        import httpx2

        def handler(body):
            done = any(isinstance(item, dict) and item.get("type") == "function_call_output" for item in body.get("input", []))
            output = ([{"type": "message", "id": "m1", "role": "assistant", "status": "completed",
                        "content": [{"type": "output_text", "text": "OK", "annotations": []}]}] if done else
                      [{"type": "function_call", "id": "fc1", "call_id": "c1", "name": "ping", "arguments": "{}", "status": "completed"}])
            return httpx2.Response(200, json={
                "id": "r1", "object": "response", "created_at": 1, "model": body["model"], "status": "completed", "output": output,
                "parallel_tool_calls": True, "tool_choice": "auto", "tools": [],
                "usage": {"input_tokens": 10, "output_tokens": 5, "total_tokens": 15,
                          "input_tokens_details": {"cached_tokens": 0}, "output_tokens_details": {"reasoning_tokens": 0}}})

        first = await self.run_on("openai", "gpt-6-luna", "sk-test-00000000000000000000", handler)
        self.assertEqual(first.headers["authorization"], "Bearer sk-test-00000000000000000000")
        self.assertEqual(first.url.path, "/v1/responses")

    async def test_google(self):
        import httpx2

        def handler(body):
            done = any("functionResponse" in part for content in body.get("contents", []) for part in content.get("parts", []))
            part = {"text": "OK"} if done else {"functionCall": {"name": "ping", "args": {}}}
            return httpx2.Response(200, json={
                "candidates": [{"content": {"role": "model", "parts": [part]}, "finishReason": "STOP"}],
                "usageMetadata": {"promptTokenCount": 10, "candidatesTokenCount": 5, "totalTokenCount": 15},
                "modelVersion": "gemini-4-neon", "responseId": "g1"})

        first = await self.run_on("google", "gemini-4-neon", "AIzaTEST0000000000000000000000000000000", handler)
        self.assertEqual(first.headers["x-goog-api-key"], "AIzaTEST0000000000000000000000000000000")
