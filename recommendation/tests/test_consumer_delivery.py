import unittest
from types import SimpleNamespace
from unittest import mock
from unittest.mock import AsyncMock

from app.messaging import rabbitmq_consumer
from app.messaging.rabbitmq_consumer import ConsumedQueue, handle_delivery


def _lane():
    return ConsumedQueue(SimpleNamespace(name="q"), "q.retry", "q.error")


def _message(headers=None):
    return SimpleNamespace(body=b"{}", headers=headers, routing_key="learning.course.updated", message_id="m1",
                           content_type="application/json", ack=AsyncMock(), nack=AsyncMock())


class HandleDeliveryTest(unittest.IsolatedAsyncioTestCase):
    async def deliver(self, error, headers=None):
        channel = SimpleNamespace(default_exchange=SimpleNamespace(publish=AsyncMock()))
        message = _message(headers)
        with mock.patch.object(rabbitmq_consumer, "process_message", AsyncMock(side_effect=error)):
            await handle_delivery(channel, _lane(), message)
        return channel, message

    async def test_a_transient_failure_goes_to_the_retry_queue(self):
        channel, message = await self.deliver(RuntimeError("db down"))
        (parked,), kwargs = channel.default_exchange.publish.call_args
        self.assertEqual(kwargs["routing_key"], "q.retry")
        self.assertEqual(parked.headers["x-retry-count"], 1)
        self.assertEqual(parked.headers["lastFailureReason"], "RuntimeError")
        message.ack.assert_awaited_once()

    async def test_a_message_that_cannot_be_read_goes_to_the_error_queue_at_once(self):
        channel, message = await self.deliver(ValueError("bad"))
        (parked,), kwargs = channel.default_exchange.publish.call_args
        self.assertEqual(kwargs["routing_key"], "q.error")
        self.assertEqual(parked.headers["failureReason"], "ValueError")
        self.assertEqual(parked.headers["failedQueue"], "q")
        message.ack.assert_awaited_once()

    async def test_retries_used_up_go_to_the_error_queue(self):
        channel, _ = await self.deliver(RuntimeError("db down"), {"x-retry-count": 3})
        (parked,), kwargs = channel.default_exchange.publish.call_args
        self.assertEqual(kwargs["routing_key"], "q.error")
        self.assertEqual(parked.headers["retryCount"], 3)


if __name__ == "__main__":
    unittest.main()
