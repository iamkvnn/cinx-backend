"""Retry and dead-letter handling for a consumer that parks a failed message instead of dropping it.

A transient failure goes to `<queue>.retry` with a per-message TTL and dead-letters back to the queue it came from;
after the last delay, or for a failure that cannot improve, the message goes to the lane's error queue. The caller
acks afterwards, so a broker error while parking leaves the message on its queue.
"""

import aio_pika

RETRY_COUNT_HEADER = "x-retry-count"
ORIGINAL_ROUTING_KEY_HEADER = "x-original-routing-key"
# Waits before each retry of a transient failure.
RETRY_DELAYS_SECONDS = (5, 30, 120)
RETRIED = "retried"
DEAD_LETTERED = "dead_lettered"


def retry_count(headers: dict) -> int:
    """Retries already made; a missing or unreadable header counts as none."""
    try:
        return max(0, int(headers.get(RETRY_COUNT_HEADER)))
    except (TypeError, ValueError):
        return 0


def original_routing_key(headers: dict, message) -> str:
    """The key the event was published under: a retried copy arrives through the default exchange under the queue's name."""
    original = headers.get(ORIGINAL_ROUTING_KEY_HEADER)
    if isinstance(original, bytes):
        original = original.decode("utf-8", errors="replace")
    return str(original or message.routing_key or "")


async def declare_retry_queue(channel, queue_name: str):
    """The queue a retried message waits in until its TTL sends it back to `queue_name`."""
    return await channel.declare_queue(
        f"{queue_name}.retry",
        durable=True,
        arguments={"x-dead-letter-exchange": "", "x-dead-letter-routing-key": queue_name},
    )


async def publish_copy(channel, message, queue_name: str, headers: dict, expiration: float | None = None) -> None:
    """Publish the same body to a queue by name, persistent, with the given headers."""
    await channel.default_exchange.publish(
        aio_pika.Message(
            body=message.body,
            content_type=message.content_type,
            message_id=message.message_id,
            headers=headers,
            delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
            expiration=expiration,
        ),
        routing_key=queue_name,
    )


async def dead_letter(channel, message, dead_queue: str, headers: dict, routing_key: str, **failure) -> None:
    """Park the message in the error queue with the failure fields the caller names."""
    await publish_copy(channel, message, dead_queue, {**headers, ORIGINAL_ROUTING_KEY_HEADER: routing_key, **failure})


async def retry_or_dead_letter(
    channel,
    message,
    *,
    retry_queue: str,
    dead_queue: str,
    headers: dict,
    routing_key: str,
    retry_failure: dict | None = None,
    dead_failure: dict | None = None,
    delays: tuple[float, ...] = RETRY_DELAYS_SECONDS,
) -> str:
    """Send a transient failure to the retry queue, or to the error queue once the delays are used up."""
    retries = retry_count(headers)
    if retries < len(delays):
        retry_headers = {
            **headers,
            RETRY_COUNT_HEADER: retries + 1,
            ORIGINAL_ROUTING_KEY_HEADER: routing_key,
            **(retry_failure or {}),
        }
        await publish_copy(channel, message, retry_queue, retry_headers, expiration=delays[retries])
        return RETRIED
    await dead_letter(channel, message, dead_queue, headers, routing_key, **(dead_failure or {}))
    return DEAD_LETTERED
