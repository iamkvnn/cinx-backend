"""The shared retry and dead-letter module (libs/python/cinx_messaging) and the assistant lane that uses it."""

import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock

from cinx_messaging import (
    DEAD_LETTERED,
    ORIGINAL_ROUTING_KEY_HEADER,
    RETRIED,
    RETRY_COUNT_HEADER,
    RETRY_DELAYS_SECONDS,
    original_routing_key,
    retry_count,
    retry_or_dead_letter,
)

from app.messaging.consumer import Consumers, Lane, PermanentFailure


def _channel():
    return SimpleNamespace(default_exchange=SimpleNamespace(publish=AsyncMock()))


def _message(headers=None, routing_key="learning.x"):
    return SimpleNamespace(body=b"{}", headers=headers, routing_key=routing_key, message_id="m1",
                           content_type="application/json", ack=AsyncMock())


def _published(channel):
    (message,), kwargs = channel.default_exchange.publish.call_args
    return kwargs["routing_key"], message


class RetryHeadersTest(unittest.TestCase):
    def test_a_missing_or_broken_count_is_zero(self):
        self.assertEqual(retry_count({}), 0)
        self.assertEqual(retry_count({RETRY_COUNT_HEADER: "x"}), 0)
        self.assertEqual(retry_count({RETRY_COUNT_HEADER: -2}), 0)
        self.assertEqual(retry_count({RETRY_COUNT_HEADER: "2"}), 2)

    def test_the_original_key_wins_over_the_queue_name(self):
        self.assertEqual(original_routing_key({}, _message()), "learning.x")
        self.assertEqual(original_routing_key({ORIGINAL_ROUTING_KEY_HEADER: b"a.b"}, _message(routing_key="q")), "a.b")


class RetryOrDeadLetterTest(unittest.IsolatedAsyncioTestCase):
    async def park(self, headers, **extra):
        channel = _channel()
        outcome = await retry_or_dead_letter(channel, _message(), retry_queue="q.retry", dead_queue="q.error",
                                             headers=headers, routing_key="a.b", **extra)
        return outcome, *_published(channel)

    async def test_a_first_failure_waits_in_the_retry_queue(self):
        outcome, queue, message = await self.park({}, retry_failure={"lastFailureReason": "Boom"})
        self.assertEqual((outcome, queue), (RETRIED, "q.retry"))
        self.assertEqual(message.headers[RETRY_COUNT_HEADER], 1)
        self.assertEqual(message.headers[ORIGINAL_ROUTING_KEY_HEADER], "a.b")
        self.assertEqual(message.headers["lastFailureReason"], "Boom")
        self.assertEqual(message.expiration, RETRY_DELAYS_SECONDS[0])

    async def test_each_retry_waits_longer(self):
        _, _, message = await self.park({RETRY_COUNT_HEADER: 2})
        self.assertEqual(message.headers[RETRY_COUNT_HEADER], 3)
        self.assertEqual(message.expiration, RETRY_DELAYS_SECONDS[2])

    async def test_after_the_last_delay_the_message_goes_to_the_error_queue(self):
        outcome, queue, message = await self.park({RETRY_COUNT_HEADER: len(RETRY_DELAYS_SECONDS)},
                                                  dead_failure={"failureReason": "Boom"})
        self.assertEqual((outcome, queue), (DEAD_LETTERED, "q.error"))
        self.assertEqual(message.headers[RETRY_COUNT_HEADER], len(RETRY_DELAYS_SECONDS))
        self.assertEqual(message.headers["failureReason"], "Boom")
        self.assertIsNone(message.expiration)


class AssistantLaneTest(unittest.IsolatedAsyncioTestCase):
    def lane(self, handler):
        return Lane("t", "ex", "q", "q.dead", ("k",), handler)

    async def run_process(self, handler, message):
        channel = _channel()
        await Consumers.__new__(Consumers)._process(channel, self.lane(handler), message, "q.retry")
        return channel

    async def test_a_permanent_failure_is_parked_with_its_reason_and_acked(self):
        async def handler(body, key, event_id):
            raise PermanentFailure("bad body")

        message = _message({})
        channel = await self.run_process(handler, message)
        queue, parked = _published(channel)
        self.assertEqual(queue, "q.dead")
        self.assertEqual(parked.headers["x-failure"], "bad body")
        message.ack.assert_awaited_once()

    async def test_a_transient_failure_is_retried_and_acked(self):
        async def handler(body, key, event_id):
            raise RuntimeError("db down")

        message = _message({})
        channel = await self.run_process(handler, message)
        queue, parked = _published(channel)
        self.assertEqual(queue, "q.retry")
        self.assertEqual(parked.headers[RETRY_COUNT_HEADER], 1)
        message.ack.assert_awaited_once()

    async def test_a_success_publishes_nothing(self):
        async def handler(body, key, event_id):
            return "applied"

        message = _message({})
        channel = await self.run_process(handler, message)
        channel.default_exchange.publish.assert_not_awaited()
        message.ack.assert_awaited_once()


if __name__ == "__main__":
    unittest.main()
