import unittest

import httpx

from tests import support


class TokenExchangerTest(unittest.IsolatedAsyncioTestCase):
    def exchanger(self, responses, clock=lambda: 0.0):
        from app.security.token_exchange import TokenExchanger

        self.requests = []

        def handler(request):
            self.requests.append(request)
            return responses.pop(0)

        return TokenExchanger(httpx.AsyncClient(transport=httpx.MockTransport(handler)), clock=clock)

    async def test_sends_rfc8693_form_and_caches_per_subject_and_audience(self):
        from urllib.parse import parse_qs

        ok = lambda token: httpx.Response(200, json={"access_token": token, "expires_in": 300})  # noqa: E731
        exchanger = self.exchanger([ok("a1"), ok("a2")])

        self.assertEqual(await exchanger.exchange("user-token", "cinx-api"), "a1")
        self.assertEqual(await exchanger.exchange("user-token", "cinx-api"), "a1")
        self.assertEqual(await exchanger.exchange("user-token", "other"), "a2")

        self.assertEqual(len(self.requests), 2)
        form = parse_qs(self.requests[0].content.decode())
        self.assertEqual(form["grant_type"], ["urn:ietf:params:oauth:grant-type:token-exchange"])
        self.assertEqual(form["subject_token"], ["user-token"])
        self.assertEqual(form["audience"], ["cinx-api"])
        self.assertEqual(form["client_id"], ["cinx-assistant"])

    async def test_cache_expires_skew_before_the_token(self):
        now = [0.0]
        ok = lambda token: httpx.Response(200, json={"access_token": token, "expires_in": 60})  # noqa: E731
        exchanger = self.exchanger([ok("a1"), ok("a2")], clock=lambda: now[0])

        await exchanger.exchange("t", "cinx-api")
        # expires_in 60 minus the 10 s skew: valid until t=50, refreshed at t=50.
        now[0] = 49.9
        self.assertEqual(await exchanger.exchange("t", "cinx-api"), "a1")
        now[0] = 50.0
        self.assertEqual(await exchanger.exchange("t", "cinx-api"), "a2")

    async def test_rejected_subject_token_is_401_and_outage_is_retryable_502(self):
        from app.core.problem import ProblemDetailException

        exchanger = self.exchanger([httpx.Response(400, json={"error": "invalid_token"}), httpx.Response(503)])
        with self.assertRaises(ProblemDetailException) as raised:
            await exchanger.exchange("expired", "cinx-api")
        self.assertEqual(raised.exception.status, 401)
        with self.assertRaises(ProblemDetailException) as raised:
            await exchanger.exchange("t", "cinx-api")
        self.assertEqual((raised.exception.status, raised.exception.retryable), (502, True))


class ServiceClientTest(unittest.IsolatedAsyncioTestCase):
    async def test_unwraps_api_response_and_never_sends_the_user_token(self):
        from app.tools.http import LEARNING, ServiceClient

        requests = []
        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport(requests))
        body = await client.request(LEARNING, "GET", "/api/v1/courses/c1/curriculum", "user-token")

        self.assertEqual(body["courseId"], "c1")
        self.assertEqual(requests[0].headers["authorization"], "Bearer exchanged:user-token")

    async def test_problem_detail_becomes_tool_error_with_code(self):
        from app.tools.http import LEARNING, ServiceClient, ToolHttpError

        client = ServiceClient(support.FakeExchanger(), transport=support.learning_transport())
        with self.assertRaises(ToolHttpError) as raised:
            await client.request(LEARNING, "GET", "/api/v1/courses/missing/curriculum", "t")
        self.assertEqual((raised.exception.status, raised.exception.code), (404, "RESOURCE_NOT_FOUND"))
        self.assertFalse(raised.exception.retryable)
        self.assertIn("Do not repeat", raised.exception.for_model())


if __name__ == "__main__":
    unittest.main()
