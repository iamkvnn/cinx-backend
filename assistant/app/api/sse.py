import json
from collections.abc import AsyncIterator
from typing import Any


async def sse(events: AsyncIterator[dict[str, Any]]) -> AsyncIterator[str]:
    async for event in events:
        # the log's seq, so a client that drops resumes after the last one it saw
        head = f"id: {event['id']}\n" if "id" in event else ""
        yield f"{head}event: {event['event']}\ndata: {json.dumps(event['data'], ensure_ascii=False)}\n\n"
