import json
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from pydantic_ai.messages import ModelRequest, ToolCallPart, ToolReturnPart, ModelResponse
from sqlalchemy import select

from app.agent.persona import Persona, Placement
from app.agent.registry import Correction
from app.capabilities import product_guide
from app.knowledge import guides
from app.knowledge.embedder import EmbeddingError
from app.knowledge.entities import KnowledgeDocument
from app.knowledge.service import KnowledgeService
from tests.support import memory_store


class Embedder:
    model = "fake-embedder"

    def __init__(self, short=False):
        self.short = short

    async def embed(self, pieces):
        return [] if self.short else [[0.1, 0.2, 0.3] for _ in pieces]


def guide(**over):
    return {"id": "subtitles", "role": "learner", "platform": "web", "title": "Turn subtitles on",
            "steps": "1. Open the lesson.", "version": 1, **over}


class SyncGuidesTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await memory_store(self)
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.manifest = Path(folder.name) / "guides.json"
        patcher = patch.object(guides, "MANIFEST", self.manifest)
        patcher.start()
        self.addCleanup(patcher.stop)

    async def sync(self, *entries, embedder=None):
        self.manifest.write_text(json.dumps(list(entries)), encoding="utf-8")
        async with self.sessions() as db:
            counts = await guides.sync_guides(KnowledgeService(db, embedder or Embedder()))
            await db.commit()
        return counts

    async def document(self):
        async with self.sessions() as db:
            return (await db.scalars(select(KnowledgeDocument))).one()

    async def test_index_then_unchanged_then_retired(self):
        self.assertEqual((await self.sync(guide()))["indexed"], 1)
        self.assertEqual((await self.sync(guide(version=2)))["unchanged"], 1)
        self.assertEqual((await self.document()).version, 2)
        self.assertEqual((await self.sync(guide(version=3, active=False)))["archived"], 1)
        self.assertIsNone((await self.document()).namespace)
        self.assertEqual((await self.sync(guide(version=4, active=False)))["archived"], 0)
        with self.assertRaisesRegex(ValueError, "Increase version"):
            await self.sync(guide(version=4))
        self.assertEqual((await self.sync(guide(version=5)))["indexed"], 1)

    async def test_a_retired_guide_that_was_never_published_is_skipped(self):
        self.assertEqual(await self.sync(guide(active=False)), {"indexed": 0, "unchanged": 0, "archived": 0})

    async def test_refusals(self):
        with self.assertRaisesRegex(ValueError, "nonempty"):
            await self.sync()
        with self.assertRaisesRegex(ValueError, "nonempty"):
            await self.sync(guide(), guide())
        with self.assertRaisesRegex(ValueError, "audience"):
            await self.sync(guide(platform="admin"))
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            await self.sync(guide(), embedder=Embedder(short=True))
        await self.sync(guide(version=2))
        with self.assertRaisesRegex(ValueError, "older"):
            await self.sync(guide(version=1))
        with self.assertRaisesRegex(ValueError, "omitted"):
            await self.sync(guide(id="other"))


def context(persona=Persona.LEARNER, platform="web", search=None, available=()):
    deps = SimpleNamespace(persona=persona, context=SimpleNamespace(platform=platform), search_knowledge=search,
                           placement=Placement.LESSON_PLAYER, available=dict.fromkeys(available))
    return SimpleNamespace(deps=deps)


def hit(document_id, score=0.5, revision=1):
    return SimpleNamespace(document_id=document_id, score=score, revision=revision, ordinal=0, title="T", content="S")


class SearchGuidesTest(unittest.IsolatedAsyncioTestCase):
    async def search(self, ctx, platform=None):
        return await product_guide.search_product_guides(ctx, "how", platform)

    async def test_asks_for_the_platform_and_says_when_search_is_down(self):
        self.assertEqual((await self.search(context(platform=None)))["status"], "ASK_PLATFORM")
        self.assertEqual((await self.search(context()))["status"], "UNAVAILABLE")
        down = AsyncMock(side_effect=EmbeddingError("down"))
        self.assertEqual((await self.search(context(search=down)))["status"], "UNAVAILABLE")

    async def test_keeps_its_own_published_guides_and_prefers_the_screen(self):
        search = AsyncMock(return_value=[
            hit("guide:learner:web:notes", 0.51), hit("guide:learner:web:subtitles", 0.50),
            hit("guide:admin:admin:review", 0.9), hit("guide:learner:web:draft", 0.8, revision=None)])
        found = await self.search(context(search=search))
        self.assertEqual([p["id"] for p in found["passages"]],
                         ["guide:learner:web:subtitles", "guide:learner:web:notes"])
        self.assertEqual(found["status"], "OK")
        search.return_value = []
        self.assertEqual((await self.search(context(search=search), "mobile"))["status"], "EMPTY")

    async def test_an_admin_is_answered_for_the_admin_site(self):
        search = AsyncMock(return_value=[])
        self.assertEqual((await self.search(context(Persona.ADMIN, None, search)))["platform"], "admin")

    async def test_policy_search_only_where_policy_is_offered(self):
        self.assertIn("error", await product_guide.search_guide_policy(context(), "refund?"))
        with patch.object(product_guide, "knowledge_search_policy", AsyncMock(return_value={"passages": []})):
            ctx = context(available=[product_guide.policy_qa.id])
            self.assertEqual(await product_guide.search_guide_policy(ctx, "refund?"), {"passages": []})


def turn(tool, content):
    return [ModelResponse(parts=[ToolCallPart(tool, {}, "c1")]),
            ModelRequest(parts=[ToolReturnPart(tool, content, "c1")])]


class GuideAnswerChecksTest(unittest.TestCase):
    def test_eligibility_needs_policy_evidence_and_its_link(self):
        empty = turn("search_guide_policy", {"passages": []})
        self.assertIsInstance(product_guide._verify("You qualify.", empty), Correction)
        url = "https://cinx.example/policy/refund"
        found = turn("search_guide_policy", {"passages": [{"url": url}]})
        self.assertIsInstance(product_guide._verify("You qualify.", found), Correction)
        self.assertIsNone(product_guide._verify(f"See {url}", found))
        self.assertIsNotNone(product_guide._verify("See https://else.example/x", found))

    def test_the_steps_must_have_been_looked_up(self):
        self.assertIsNotNone(product_guide._checked([], None))
        self.assertIsNone(product_guide._checked(turn("search_product_guides", {}), None))
