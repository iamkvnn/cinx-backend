import asyncio
import unittest
from unittest import mock

import httpx

from app.core import http_clients
from app.security import service_token


class SharedClientTest(unittest.IsolatedAsyncioTestCase):
    async def asyncTearDown(self):
        await http_clients.close_all()

    async def test_one_client_per_base_url_is_reused_on_a_loop(self):
        first = http_clients.shared_client("http://learning")
        self.assertIs(first, http_clients.shared_client("http://learning"))
        self.assertIsNot(first, http_clients.shared_client("http://commerce"))

    async def test_a_closed_client_is_replaced(self):
        first = http_clients.shared_client("http://learning")
        await first.aclose()
        self.assertIsNot(first, http_clients.shared_client("http://learning"))

    async def test_a_transport_gets_a_throwaway_client_not_the_shared_one(self):
        transport = httpx.MockTransport(lambda request: httpx.Response(200, json={"ok": True}))
        async with http_clients.client_for("http://learning", transport) as client:
            self.assertIsNot(client, http_clients.shared_client("http://learning"))
            self.assertEqual((await client.get("/x")).json(), {"ok": True})

    async def test_internal_get_sends_the_token_and_drops_empty_params(self):
        seen = {}

        def handler(request: httpx.Request) -> httpx.Response:
            seen["auth"] = request.headers["authorization"]
            seen["accept"] = request.headers.get("accept")
            seen["query"] = request.url.query.decode()
            return httpx.Response(200, json={})

        await http_clients.internal_get("http://learning", "t1", "/internal/x", params={"a": 1, "b": None}, timeout=1,
                                        transport=httpx.MockTransport(handler))
        self.assertEqual(seen, {"auth": "Bearer t1", "accept": "application/json", "query": "a=1"})


class ServiceTokenLockTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        service_token._tokens.clear()
        service_token._locks.clear()

    async def test_a_cached_audience_is_not_held_up_by_another_audience_being_fetched(self):
        import time

        service_token._tokens["cinx-learning-internal"] = (time.monotonic() + 60, "cached")
        release = asyncio.Event()

        async def slow_post(*args, **kwargs):
            await release.wait()
            return httpx.Response(200, json={"access_token": "fresh", "expires_in": 60},
                                  request=httpx.Request("POST", "http://auth/oauth/token"))

        client = mock.Mock()
        client.post = slow_post
        with mock.patch.object(service_token, "shared_client", return_value=client):
            fetching = asyncio.create_task(service_token.service_access_token("cinx-commerce-internal"))
            await asyncio.sleep(0)
            token = await asyncio.wait_for(service_token.service_access_token("cinx-learning-internal"), timeout=1)
            self.assertEqual(token, "cached")
            release.set()
            self.assertEqual(await fetching, "fresh")

    async def test_callers_for_one_audience_share_a_single_request(self):
        calls = 0

        async def post(*args, **kwargs):
            nonlocal calls
            calls += 1
            await asyncio.sleep(0)
            return httpx.Response(200, json={"access_token": "fresh", "expires_in": 60},
                                  request=httpx.Request("POST", "http://auth/oauth/token"))

        client = mock.Mock()
        client.post = post
        with mock.patch.object(service_token, "shared_client", return_value=client):
            tokens = await asyncio.gather(*(service_token.service_access_token("a") for _ in range(3)))
        self.assertEqual(tokens, ["fresh"] * 3)
        self.assertEqual(calls, 1)


if __name__ == "__main__":
    unittest.main()
