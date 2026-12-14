"""Multi-turn conversations, one session each, stored for grading:
python -m evals.conversations --out runs.json [--k 2] [--only <id>...] [--chats long.json].

Nothing passes or fails here: a person or a grader reads the answers. A chat marked heldOut was never
used to tune the assistant.
"""

import argparse
import asyncio
import json
import time
from pathlib import Path

from app.agent.deps import PageContext
from app.agent.persona import Placement
from app.sessions.chat import ChatRequest
from evals import harness, measure

CHATS = Path(__file__).parent / "conversations.json"
LESSON = {"courseId": "c-python", "lessonId": "c-python-l22"}


async def turn(service, sessions, chat: dict, attempt: int, index: int, session_id: str | None) -> tuple[dict, str | None]:
    lesson = chat["place"] == "lesson"
    request = ChatRequest(message=chat["turns"][index], sessionId=session_id,
                          placement=Placement.LESSON_PLAYER if lesson else Placement.HOME,
                          context=PageContext(**(LESSON if lesson else {})))
    first, started, events, error = len(measure.CALLS), time.monotonic(), [], None
    try:
        async with sessions() as db:
            prepared = await service.prepare(db, harness.EVAL_USER, request, f"{chat['id']}-{attempt}-{index}")
        session_id = prepared.session_id
        events = [event async for event in service.stream(harness.EVAL_USER, prepared)]
    except Exception as exc:  # a provider failure is a lost turn, the run goes on
        error = f"{type(exc).__name__}: {str(exc)[:200]}"
    error = next((e["data"].get("code") for e in events if e["event"] == "error"), error)
    row = {"chat": chat["id"], "heldOut": chat.get("heldOut", False), "attempt": attempt, "turn": index + 1,
           "message": request.message, "error": error,
           "answer": next((e["data"]["answer"] for e in events if e["event"] == "done"), ""),
           "capabilities": [e["data"]["capabilityId"] for e in events if e["event"] == "capability_selected"],
           "tools": [[e["data"]["name"], e["data"].get("input")] for e in events if e["event"] == "tool_start"],
           **measure.since(first, started)}
    return row, session_id


async def main(out: str, k: int, only: list[str] | None = None, source: Path = CHATS) -> None:
    chats = [c for c in json.loads(source.read_text(encoding="utf-8")) if not only or c["id"] in only]
    service, sessions = await harness.open_service({"learner_lesson_tutor", "learner_policy_qa"}, measure.resolver)
    rows: list[dict] = []
    for attempt in range(k):
        for chat in chats:
            session_id = None
            for index in range(len(chat["turns"])):
                row, session_id = await turn(service, sessions, chat, attempt, index, session_id)
                rows.append(row)
                Path(out).write_text(json.dumps(rows, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
                print(chat["id"], attempt, index + 1, row["error"] or "ok", row["seconds"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True)
    parser.add_argument("--k", type=int, default=2)
    parser.add_argument("--only", nargs="+")
    parser.add_argument("--chats", type=lambda name: Path(__file__).parent / name, default=CHATS)
    arguments = parser.parse_args()
    asyncio.run(main(arguments.out, arguments.k, arguments.only, arguments.chats))
