"""Shared fakes: an in-memory store, users, a scripted model and a fake learning service."""

import json
import os

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")

import httpx  # noqa: E402
from pydantic_ai.models.function import DeltaToolCall, FunctionModel  # noqa: E402
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine  # noqa: E402

import app.capabilities  # noqa: E402,F401
from app.core.database import Base, import_entities  # noqa: E402
from app.security.auth import RequestUser  # noqa: E402


LEARNER_PERMISSIONS = frozenset({"assistant.agent.use.learner", "assistant.action.approve.self"})


async def memory_store(test) -> async_sessionmaker:
    """A fresh schema per test, disposed when the test ends."""
    from sqlalchemy import event

    import_entities()
    engine = create_async_engine("sqlite+aiosqlite:///:memory:")
    test.addAsyncCleanup(engine.dispose)

    @event.listens_for(engine.sync_engine, "connect")
    def _enforce_foreign_keys(connection, _):
        # SQLite ignores foreign keys unless asked; Postgres always enforces them.
        connection.execute("PRAGMA foreign_keys=ON")
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    return async_sessionmaker(engine, expire_on_commit=False)


async def file_store(test) -> async_sessionmaker:
    """A fresh schema in a file, one connection per session: concurrent sessions (a running turn and its tail)
    commit and roll back apart, as they do on Postgres; the in-memory store shares one connection."""
    import tempfile

    from sqlalchemy import event
    from sqlalchemy.pool import NullPool

    import_entities()
    # Windows cannot delete a file a cancelled connect left open; the folder is then left behind
    folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
    test.addCleanup(folder.cleanup)
    engine = create_async_engine(f"sqlite+aiosqlite:///{folder.name}/store.db", poolclass=NullPool)
    test.addAsyncCleanup(engine.dispose)

    @event.listens_for(engine.sync_engine, "connect")
    def _enforce_foreign_keys(connection, _):
        connection.execute("PRAGMA foreign_keys=ON")
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    return async_sessionmaker(engine, expire_on_commit=False)


def snapshot(user_id: str, limit: int | None = 350, version: int = 1, status: str = "ACTIVE", event_id=None,
             reconcile_by="2099-01-01T00:00:00Z", unlimited: bool = False, **feature) -> dict:
    """A commerce.subscription.entitlements.changed payload granting AI credits."""
    credits = {"key": "assistant.credits", "type": "QUOTA", "limit": limit, "unlimited": unlimited,
               "unit": "CREDIT", "resetPolicy": "CALENDAR_MONTH", "effectiveUntil": None, **feature}
    return {
        "eventId": event_id or f"ev-{user_id}-{version}", "subjectType": "USER", "subjectId": user_id,
        "userId": user_id, "entitlementVersion": version, "accessStatus": status,
        "effectiveFrom": "2026-01-01T00:00:00Z", "accessEffectiveUntil": None, "reconcileBy": reconcile_by,
        "currentPeriodStart": None, "currentPeriodEnd": None, "sources": [], "occurredAt": "2026-10-01T00:00:00Z",
        "features": [credits, {"key": "recommendation.agent.advanced", "type": "BOOLEAN", "enabled": False,
                               "effectiveUntil": None}],
    }


async def grant_credits(sessions, user_id: str, limit: int | None = 350, **kwargs) -> None:
    from datetime import datetime, timezone

    from app.billing.projection import apply_snapshot

    async with sessions() as db:
        await apply_snapshot(db, snapshot(user_id, limit, **kwargs), datetime.now(timezone.utc))
        await db.commit()


def user(user_id="u1", permissions=LEARNER_PERMISSIONS, token=None, mfa=False) -> RequestUser:
    return RequestUser(user_id, token or f"token-{user_id}", frozenset(), frozenset(permissions), mfa)


def call(name: str, args: dict, call_id: str) -> dict:
    return {0: DeltaToolCall(name=name, json_args=json.dumps(args), tool_call_id=call_id)}


def scripted_model(steps: list) -> tuple[FunctionModel, list]:
    """Each step is a str (text answer), (tool_name, args), or a list of both for one reply that says something and
    then calls a tool. Returns the model and the prompts it saw."""
    remaining = list(steps)
    seen: list = []

    async def stream(messages, info):
        seen.append(messages)
        step = remaining.pop(0)
        calls = 0
        for piece in step if isinstance(step, list) else [step]:
            if isinstance(piece, str):
                yield piece
            else:
                # several calls of one reply each take their own slot and id
                suffix = f"-{calls}" if calls else ""
                yield {calls: call(piece[0], piece[1], f"c{len(seen)}{suffix}")[0]}
                calls += 1

    return FunctionModel(stream_function=stream), seen


def picks(info, capability_id: str | None, new_path: bool = False, question: str = ""):
    """The router's answer when this call is the router's, else None: put it first in a scripted `function`."""
    from pydantic_ai.messages import ModelResponse, TextPart

    if "You route a learner's message" not in (info.instructions or ""):
        return None
    return ModelResponse(parts=[TextPart(json.dumps({"capability_id": capability_id or "none", "new_path": new_path,
                                                          "question": question}))])


class FakeEmbedder:
    """Hashed bag of words: texts sharing words are close, unrelated texts are near orthogonal."""

    model = "fake-bow"

    def __init__(self, dimensions: int = 256, fail: bool = False):
        self.dimensions = dimensions
        self.fail = fail
        self.calls = 0

    async def embed(self, texts):
        import re

        from app.knowledge.embedder import EmbeddingError, normalize

        self.calls += 1
        if self.fail:
            raise EmbeddingError("down")
        vectors = []
        for text in texts:
            vector = [0.0] * self.dimensions
            for word in re.findall(r"\w+", text.lower()):
                vector[sum(map(ord, word)) % self.dimensions] += 1.0
            vectors.append(normalize(vector))
        return vectors

    async def embed_query(self, text):
        return (await self.embed([text]))[0]


class FakeExchanger:
    def __init__(self):
        self.calls: list[tuple[str, str]] = []

    async def exchange(self, subject_token: str, audience: str) -> str:
        self.calls.append((subject_token, audience))
        return f"exchanged:{subject_token}"


def course_access(handler, allowed: bool = True):
    """Wraps a learning fake so it also answers whether the caller still takes part in a course."""
    def answer(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.startswith("/api/v1/learning/course-progress/") and path.endswith("/participation"):
            return httpx.Response(200, json={"success": True, "message": "", "data": allowed})
        return handler(request)

    return answer


VTT = "WEBVTT\n\n00:00:05.000 --> 00:00:08.000\nrange dừng trước số bạn đưa vào.\n"


def learning_transport(record: list | None = None, path_status: int = 200, search_status: int = 200) -> httpx.MockTransport:
    """Learning and recommendation fakes: two courses, three lessons each; creating a path answers path_status."""
    courses = [{"id": "c1", "title": "Python"}, {"id": "c2", "title": "Data"}]
    curricula = {
        c["id"]: {"courseId": c["id"], "sections": [{"title": "S", "lessons": [
            {"id": f"{c['id']}-l{i}", "title": f"L{i}"} for i in (1, 2, 3)
        ]}]}
        for c in courses
    }

    def handler(request: httpx.Request) -> httpx.Response:
        if record is not None:
            record.append(request)
        path = request.url.path
        if path.endswith("/videos/subtitles"):
            subtitle = {"id": "s1", "languageCode": "vi", "status": "READY", "source": "AI_GENERATED"}
            return httpx.Response(200, json={"success": True, "message": "", "data": [subtitle]})
        if path.endswith("/subtitles/s1/content"):
            content = {"subtitleId": "s1", "content": VTT}
            return httpx.Response(200, json={"success": True, "message": "", "data": content})
        if path == "/api/v1/recommendations/search":
            if search_status != 200:
                return httpx.Response(search_status, json={"code": "UPSTREAM", "detail": "search down"})
            results = [{"courseId": c["id"], "title": c["title"], "access": "PURCHASE_REQUIRED"} for c in courses]
            return httpx.Response(200, json={"query": request.url.params.get("query"), "topicMatched": True,
                                             "results": results})
        if path == "/api/v1/courses":
            return httpx.Response(200, json={"success": True, "message": "", "data": courses, "meta": {}})
        if path.endswith("/curriculum"):
            course_id = path.split("/")[4]
            if course_id in curricula:
                return httpx.Response(200, json={"success": True, "message": "", "data": curricula[course_id]})
            return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no course"})
        if path == "/api/v1/learning/paths":
            if path_status != 200:
                return httpx.Response(path_status, json={"code": "LEARNING_PATH_ALREADY_ACTIVE", "detail": "busy"})
            return httpx.Response(200, json={"success": True, "message": "", "data": {"id": "p1", "status": "ACTIVE"}})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "unknown"})

    return httpx.MockTransport(course_access(handler))


VAULT_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="  # base64 of 32 test bytes, not a real key


async def model_entry(sessions, *, kind="anthropic", provider_id=None, entry_id="e1", model_name="model-x", label="Model X",
                      platform=False, own_key=True, tier=None, provider_key=None, base_url=None, thinking=None):
    """One provider and one entry of the model catalog."""
    from app.models.entities import ModelEntry, ModelProvider
    from app.models.service import PLATFORM_OWNER, utcnow
    from app.models.vault import Vault, last4

    provider_id = provider_id or kind
    async with sessions() as db:
        if await db.get(ModelProvider, provider_id) is None:
            sealed = Vault(VAULT_KEY).seal(provider_key, PLATFORM_OWNER, provider_id) if provider_key else None
            db.add(ModelProvider(id=provider_id, kind=kind, label=kind, base_url=base_url, key_cipher=sealed,
                                 key_last4=last4(provider_key) if provider_key else None, enabled=True, updated_at=utcnow()))
            await db.flush()
        db.add(ModelEntry(id=entry_id, provider_id=provider_id, model_name=model_name, label=label, thinking=thinking,
                          input_weight=2.0, output_weight=8.0, context_window=500_000, platform_enabled=platform,
                          own_key_enabled=own_key, serves_tier=tier, updated_at=utcnow()))
        await db.commit()


async def own_key(sessions, user_id="u1", kind="anthropic", secret="sk-ant-test-0000000000000000abcd", status="VALID"):
    """A stored key of the user for one provider."""
    import uuid

    from app.models.entities import UserModelKey
    from app.models.service import utcnow
    from app.models.vault import Vault, last4

    async with sessions() as db:
        db.add(UserModelKey(id=str(uuid.uuid4()), user_id=user_id, provider_kind=kind,
                            key_cipher=Vault(VAULT_KEY).seal(secret, user_id, kind), key_last4=last4(secret), status=status,
                            validated_at=utcnow(), created_at=utcnow()))
        await db.commit()


async def hand_off(sessions, action_id: str, approver: str) -> None:
    """The state the approval leaves for the executor, which only claims an APPROVED action."""
    from app.actions.entities import PendingAction

    async with sessions() as db:
        action = await db.get(PendingAction, action_id)
        action.status, action.decided_by = "APPROVED", approver
        await db.commit()


async def sent_back_texts(sessions) -> list[str]:
    """What the model was told when a tool call or an answer of the latest turn was sent back to it, oldest first.

    Read from the stored turn: what the model function receives is the library's rendering of it, which changes."""
    from pydantic_ai import ModelMessagesTypeAdapter
    from sqlalchemy import select

    from app.agent.turns import sent_back
    from app.sessions.entities import AgentTurn

    async with sessions() as db:
        turn = (await db.scalars(select(AgentTurn).order_by(AgentTurn.created_at.desc()).limit(1))).one()
    messages = ModelMessagesTypeAdapter.validate_python(turn.model_messages or [])
    return [str(part.content) for message in messages for part in message.parts if sent_back(part)]
