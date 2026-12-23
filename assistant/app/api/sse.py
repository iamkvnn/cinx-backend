import json
from collections.abc import AsyncIterator
from typing import Any


async def sse(events: AsyncIterator[dict[str, Any]], *, turn_id: str) -> AsyncIterator[str]:
    async for event in events:
        # the log's seq, so a client that drops resumes after the last one it saw
        head = f"id: {event['id']}\n"
        # Older event logs may still contain raw tool arguments.
        payload = event["data"]
        if event["event"] == "tool_start":
            payload = {**payload, "input": {}}
        data = {"v": 2, "turnId": turn_id, "seq": event["id"], "data": payload}
        yield f"{head}event: {event['event']}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"
