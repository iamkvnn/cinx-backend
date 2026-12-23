import json
import unittest
from unittest.mock import patch

from app.agent.runtime import stream_turn

from sqlalchemy import func, select

from tests import support


REFUND = ("Chính sách hoàn tiền", "Học viên được hoàn tiền trong vòng 7 ngày nếu đã học dưới 30% khóa học.")
CERT = ("Chứng chỉ", "Chứng chỉ được cấp khi hoàn thành mọi bài học và đạt điểm quiz từ 80 trở lên.")


class ChunkTest(unittest.TestCase):
    def test_windows_overlap_and_cover_the_text(self):
        from app.knowledge.service import chunk

        text = "x" * 2500
        pieces = chunk(text, size=1200, overlap=150)
        # starts at 0, 1050, 2100: the last window holds the final 400 characters.
        self.assertEqual([len(p) for p in pieces], [1200, 1200, 400])

    def test_whitespace_collapses_and_empty_gives_nothing(self):
        from app.knowledge.service import chunk

        self.assertEqual(chunk("a \n\n  b"), ["a b"])
        self.assertEqual(chunk("   "), [])


class KnowledgeServiceTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()

    async def put(self, doc_id, title, content, version=1):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            count = await KnowledgeService(db, self.embedder).replace_document(
                document_id=doc_id, source_type="POLICY", title=title, content=content,
                source_url=f"/policies/{doc_id}", version=version, published_at=None)
            await db.commit()
            return count

    async def search(self, query, top_k=5):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            return await KnowledgeService(db, self.embedder).search(query, "POLICY", top_k)

    async def test_search_ranks_the_matching_policy_first(self):
        await self.put("refund", *REFUND)
        await self.put("cert", *CERT)
        passages = await self.search("hoàn tiền trong bao nhiêu ngày")
        self.assertEqual(passages[0].document_id, "refund")
        self.assertEqual(passages[0].source_url, "/policies/refund")

    async def test_unrelated_query_returns_nothing_under_the_floor(self):
        await self.put("refund", *REFUND)
        self.assertEqual(await self.search("zebra quantum"), [])

    async def test_republish_replaces_chunks_and_older_version_is_ignored(self):
        from app.knowledge.entities import KnowledgeChunk

        await self.put("refund", *REFUND, version=2)
        await self.put("refund", "Chính sách hoàn tiền", "Hoàn tiền trong 14 ngày.", version=3)
        self.assertEqual(await self.put("refund", *REFUND, version=1), 0)
        async with self.sessions() as db:
            chunks = (await db.scalars(select(KnowledgeChunk))).all()
        self.assertEqual(len(chunks), 1)
        self.assertIn("14 ngày", chunks[0].content)

    async def test_vectors_of_another_model_are_not_searched(self):
        await self.put("refund", *REFUND)
        self.embedder.model = "other-model"
        self.assertEqual(await self.search("hoàn tiền"), [])


class ShortMaterialTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()

    async def search(self, whole_under):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            return await KnowledgeService(db, self.embedder).search("hoàn tiền", "MATERIAL", 2, "c1", whole_under)

    async def test_a_short_file_comes_back_whole_and_a_long_one_by_passages(self):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            pieces = [f"hoàn tiền đoạn {n}" for n in range(5)]
            await KnowledgeService(db, self.embedder).write_embedded(
                document_id="m1", source_type="MATERIAL", title="bai.docx", source_url=None, namespace="c1",
                content_hash="h", pieces=pieces, vectors=await self.embedder.embed(pieces))
            await db.commit()
        whole = await self.search(whole_under=20_000)
        self.assertGreater(len(whole), 2)
        self.assertEqual([p.ordinal for p in whole], sorted(p.ordinal for p in whole))
        self.assertLessEqual(len(await self.search(whole_under=10)), 2)


class PolicyConsumerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()

    async def deliver(self, routing_key, payload, event_id):
        from app.messaging.consumer import handle_policy

        return await handle_policy(self.sessions, json.dumps(payload).encode(), routing_key, event_id, self.embedder)

    def published(self, **overrides):
        return {"documentId": "policy-refund", "title": REFUND[0], "content": REFUND[1], "sourceType": "POLICY",
                "sourceUrl": "/policies/refund", "versionNumber": 1, "publishedAt": "2026-10-01T09:00:00", **overrides}

    async def documents(self):
        from app.knowledge.entities import KnowledgeDocument

        async with self.sessions() as db:
            return (await db.scalar(select(func.count()).select_from(KnowledgeDocument)))

    async def test_publish_then_redelivery_is_applied_once(self):
        self.assertEqual(await self.deliver("user.policy.published", self.published(), "e1"), "applied")
        calls = self.embedder.calls
        self.assertEqual(await self.deliver("user.policy.published", self.published(), "e1"), "duplicate")
        self.assertEqual(self.embedder.calls, calls)  # no second embedding for a duplicate
        self.assertEqual(await self.documents(), 1)

    async def test_archive_removes_the_document(self):
        await self.deliver("user.policy.published", self.published(), "e1")
        self.assertEqual(await self.deliver("user.policy.archived", {"documentId": "policy-refund"}, "e2"), "archived")
        self.assertEqual(await self.documents(), 0)

    async def test_published_without_content_is_permanent(self):
        from app.messaging.consumer import PermanentFailure

        with self.assertRaises(PermanentFailure):
            await self.deliver("user.policy.published", self.published(content=None), "e3")

    async def test_embedding_outage_is_transient_and_writes_nothing(self):
        from app.knowledge.embedder import EmbeddingError

        self.embedder.fail = True
        with self.assertRaises(EmbeddingError):
            await self.deliver("user.policy.published", self.published(), "e4")
        self.embedder.fail = False
        # Retried later, the same event still applies: the failed attempt did not mark it done.
        self.assertEqual(await self.deliver("user.policy.published", self.published(), "e4"), "applied")


class PolicyAnswerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.governance.service import GovernanceService
        from app.knowledge.service import KnowledgeService

        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
            await KnowledgeService(db, self.embedder).replace_document(
                document_id="refund", source_type="POLICY", title=REFUND[0], content=REFUND[1],
                source_url="/policies/refund", version=1, published_at=None)
            await db.commit()
        await support.grant_credits(self.sessions, "u1")

    async def test_answering_without_searching_is_sent_back(self):
        from app.sessions.chat import ChatRequest, ChatService
        from app.tools.http import ServiceClient

        model, seen = support.scripted_model([
            ("select_capability", {"capability_id": "learner.policy_qa"}),
            "Bạn được hoàn tiền trong 30 ngày.",
            ("knowledge_search_policy", {"question": "hoàn tiền bao nhiêu ngày"}),
            "Theo Chính sách hoàn tiền: trong vòng 7 ngày.",
        ])
        service = ChatService(self.sessions, client=ServiceClient(support.FakeExchanger(), transport=support.learning_transport()),
                              model_resolver=lambda tier: model, embedder=self.embedder)
        async with self.sessions() as db:
            prepared = await service.prepare(db, support.user("u1"), ChatRequest(message="hoàn tiền?"), "k")
        # the agent loop, which a conversation that stays on its topic still runs; the lane searches by code itself
        with patch("app.sessions.chat.stream_lanes", stream_turn):
            events = [e async for e in service.stream(support.user("u1"), prepared)]
        self.assertEqual(events[-1]["data"]["answer"], "Theo Chính sách hoàn tiền: trong vòng 7 ngày.")
        tool_return = [p for m in seen[-1] for p in m.parts if p.part_kind == "tool-return"
                       and p.tool_name == "knowledge_search_policy"][0]
        from app.core.config import settings

        # the web app's origin comes from the environment; the path is what this checks
        self.assertEqual(tool_return.content["passages"][0]["url"], f"{settings.WEB_APP_BASE_URL.rstrip('/')}/policies/refund")


if __name__ == "__main__":
    unittest.main()
