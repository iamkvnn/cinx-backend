import json
import unittest
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest.mock import patch

from sqlalchemy import select

from tests import support


NOW = datetime(2026, 10, 8, 12, 0, tzinfo=timezone.utc)
VTT_A = "WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nException handler bắt lỗi\n\n00:03:40.000 --> 00:03:45.000\nRestControllerAdvice gom xử lý lỗi"
VTT_B = "WEBVTT\n\n00:00:02.000 --> 00:00:05.000\nDependency injection trong Spring"


def course(published=True, tracks=None):
    tracks = tracks if tracks is not None else {"l1": [("t1", VTT_A, "h1")], "l2": [("t2", VTT_B, "h2")]}
    return {"courseId": "c1", "published": published, "lessons": [
        {"lessonId": lesson, "title": f"Bài {lesson}",
         "tracks": [{"trackId": t, "languageCode": "vi", "isDefault": True, "content": c, "sha256": h} for t, c, h in items]}
        for lesson, items in tracks.items()]}


class PassagesTest(unittest.TestCase):
    def test_each_passage_opens_with_its_first_cue_time(self):
        from app.knowledge.transcripts import passages

        out = passages(VTT_A, max_chars=1000)
        self.assertEqual(out, ["[00:01] Exception handler bắt lỗi [03:40] RestControllerAdvice gom xử lý lỗi"])

    def test_a_long_passage_is_marked_again_every_fifteen_seconds(self):
        from app.knowledge.transcripts import passages

        track = "WEBVTT\n\n" + "".join(f"00:00:{at:02d}.000 --> 00:00:{at + 4:02d}.000\ncâu {at}\n\n" for at in (0, 8, 16, 24, 32))
        self.assertEqual(passages(track, max_chars=1000), ["[00:00] câu 0 câu 8 [00:16] câu 16 câu 24 [00:32] câu 32"])

    def test_cues_split_when_a_passage_would_pass_the_limit(self):
        from app.knowledge.transcripts import passages

        # the first cue is 25 characters; with a 30-character limit the second starts a new passage at 03:40
        self.assertEqual([p.split("]")[0] + "]" for p in passages(VTT_A, max_chars=30)], ["[00:01]", "[03:40]"])


class IndexerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()
        self.data = course()

    async def fetch(self, course_id):
        return self.data

    def indexer(self):
        from app.knowledge.transcripts import TranscriptIndexer

        return TranscriptIndexer(self.sessions, self.embedder, self.fetch)

    async def documents(self):
        from app.knowledge.entities import KnowledgeDocument

        async with self.sessions() as db:
            return {d.id: d for d in (await db.scalars(select(KnowledgeDocument))).all()}

    async def test_first_index_embeds_every_track_in_the_course_namespace(self):
        result = await self.indexer().reindex("c1")
        docs = await self.documents()
        self.assertEqual((result.embedded, result.kept, result.dropped), (2, 0, 0))
        self.assertEqual(set(docs), {"transcript:c1:l1:t1", "transcript:c1:l2:t2"})
        self.assertEqual({d.namespace for d in docs.values()}, {"c1"})
        self.assertEqual(docs["transcript:c1:l1:t1"].source_url, "/learning/c1?lessonId=l1")

    async def test_unchanged_hash_is_not_embedded_again_and_a_removed_track_is_dropped(self):
        await self.indexer().reindex("c1")
        calls = self.embedder.calls
        self.data = course(tracks={"l1": [("t1", VTT_A, "h1")]})
        result = await self.indexer().reindex("c1")
        self.assertEqual((result.embedded, result.kept, result.dropped), (0, 1, 1))
        self.assertEqual(self.embedder.calls, calls)
        self.assertEqual(set(await self.documents()), {"transcript:c1:l1:t1"})

    async def test_unpublished_course_drops_everything(self):
        await self.indexer().reindex("c1")
        self.data = course(published=False, tracks={})
        result = await self.indexer().reindex("c1")
        self.assertEqual(result.dropped, 2)
        self.assertEqual(await self.documents(), {})

    async def test_search_stays_inside_the_course(self):
        from app.knowledge.service import KnowledgeService

        await self.indexer().reindex("c1")
        async with self.sessions() as db:
            service = KnowledgeService(db, self.embedder)
            await service.write_embedded(document_id="transcript:c2:x:y", source_type="TRANSCRIPT", title="Khác",
                                         source_url=None, namespace="c2", content_hash="z",
                                         pieces=["[00:01] RestControllerAdvice gom xử lý lỗi"],
                                         vectors=await self.embedder.embed(["[00:01] RestControllerAdvice gom xử lý lỗi"]))
            await db.commit()
        async with self.sessions() as db:
            found = await KnowledgeService(db, self.embedder).search("RestControllerAdvice xử lý lỗi", "TRANSCRIPT", 5, "c1")
        self.assertTrue(found)
        self.assertEqual({p.document_id.split(":")[1] for p in found}, {"c1"})


class ReindexQueueTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.now = NOW

    async def request(self, course_id="c1"):
        from app.knowledge.transcripts import request_reindex

        async with self.sessions() as db:
            await request_reindex(db, course_id, self.now)
            await db.commit()

    async def row(self, course_id="c1"):
        from app.knowledge.entities import TranscriptReindex

        async with self.sessions() as db:
            return await db.get(TranscriptReindex, course_id)

    async def test_a_burst_of_events_keeps_the_first_due_time(self):
        await self.request()
        self.now = NOW + timedelta(seconds=30)
        await self.request()
        # default delay 60 s from the first event: due at 12:01:00, not 12:01:30
        self.assertEqual((await self.row()).due_at.replace(tzinfo=timezone.utc), NOW + timedelta(seconds=60))

    async def test_an_event_during_a_run_keeps_the_course_queued(self):
        from app.knowledge.transcripts import reindex_due

        await self.request()
        sessions = self.sessions

        class Rearming:
            async def reindex(inner, course_id):
                # learning was read; a new change arrives before the run finishes
                self.now = NOW + timedelta(seconds=90)
                await self.request(course_id)
                return SimpleNamespace(embedded=0, kept=0, dropped=0)

        done = await reindex_due(sessions, Rearming(), now=lambda: max(self.now, NOW + timedelta(seconds=61)))
        self.assertEqual(done, 1)
        row = await self.row()
        self.assertIsNotNone(row)
        self.assertEqual(row.due_at.replace(tzinfo=timezone.utc), NOW + timedelta(seconds=150))

    async def test_failure_backs_off_then_gives_up(self):
        from app.knowledge.transcripts import MAX_ATTEMPTS, reindex_due

        await self.request()

        class Failing:
            async def reindex(self, course_id):
                raise RuntimeError("learning down")

        clock = NOW + timedelta(seconds=61)
        for attempt in range(1, MAX_ATTEMPTS + 1):
            await reindex_due(self.sessions, Failing(), now=lambda: clock)
            row = await self.row()
            if attempt < MAX_ATTEMPTS:
                self.assertEqual(row.attempts, attempt)
                clock = row.due_at.replace(tzinfo=timezone.utc)
        self.assertIsNone(await self.row())


class TranscriptConsumerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    async def test_same_event_twice_queues_once(self):
        from app.messaging.consumer import handle_transcripts

        body = json.dumps({"eventId": "e1", "courseId": "c1", "reason": "TRACK_CHANGED"}).encode()
        self.assertEqual(await handle_transcripts(self.sessions, body, "e1", clock=lambda: NOW), "queued")
        self.assertEqual(await handle_transcripts(self.sessions, body, "e1", clock=lambda: NOW), "duplicate")

    async def test_event_without_course_is_permanent(self):
        from app.messaging.consumer import PermanentFailure, handle_transcripts

        with self.assertRaises(PermanentFailure):
            await handle_transcripts(self.sessions, b'{"reason": "PUBLISHED"}', "e2")


class TranscriptToolTest(unittest.IsolatedAsyncioTestCase):
    """The tutor's search returns only passages of lessons learning lets this learner open."""

    async def test_locked_lessons_are_left_out(self):
        from app.capabilities.learner.tutor import learning_search_course_transcripts
        from app.knowledge.service import Passage
        from app.tools.http import ToolHttpError

        passages = [Passage("transcript:c1:open:t1", "Bài mở", None, "[00:01] a", 0.9),
                    Passage("transcript:c1:locked:t2", "Bài khoá", None, "[00:02] b", 0.8)]
        asked = []

        class Client:
            async def request(self, upstream, method, path, token, **kwargs):
                asked.append(path)
                if "/locked/" in path:
                    raise ToolHttpError(403, "LESSON_LOCKED", "locked", False)
                return []

        async def search(query, source, top_k, namespace):
            self.assertEqual((source, namespace), ("TRANSCRIPT", "c1"))
            return passages

        deps = SimpleNamespace(context=SimpleNamespace(courseId="c1"), search_knowledge=search, client=Client(),
                               user=support.user("u1"))
        result = await learning_search_course_transcripts(SimpleNamespace(deps=deps), "a")
        self.assertEqual([r["lessonId"] for r in result["results"]], ["open"])
        self.assertEqual(len(asked), 2)

    async def test_found_follows_the_floor_and_keywords_of_the_hybrid_search(self):
        from app.capabilities.learner.tutor import learning_search_course_transcripts
        from app.core.config import settings
        from app.knowledge.service import KnowledgeService

        sessions, embedder = await support.memory_store(self), support.FakeEmbedder()
        excerpt = "[03:40] RestControllerAdvice gom xử lý lỗi của mọi controller về một chỗ"
        async with sessions() as db:
            await KnowledgeService(db, embedder).write_embedded(
                document_id="transcript:c1:l1:t1", source_type="TRANSCRIPT", title="Bài l1", source_url=None,
                namespace="c1", content_hash=None, pieces=[excerpt], vectors=await embedder.embed([excerpt]))
            await db.commit()

        class Client:
            async def request(self, upstream, method, path, token, **kwargs):
                return []

        async def search(query, source, top_k, namespace):
            async with sessions() as db:
                return await KnowledgeService(db, embedder).search(query, source, top_k, namespace)

        deps = SimpleNamespace(context=SimpleNamespace(courseId="c1"), search_knowledge=search, client=Client(),
                               user=support.user("u1"))
        with patch.object(settings, "TRANSCRIPT_MIN_SCORE", 0.9):
            found = await learning_search_course_transcripts(SimpleNamespace(deps=deps), "RestControllerAdvice là gì")
            missing = await learning_search_course_transcripts(SimpleNamespace(deps=deps), "Docker compose là gì")
        self.assertTrue(found["found"])
        self.assertEqual(found["results"][0]["excerpt"], excerpt)
        self.assertEqual(found["results"][0]["matchedBy"], "keyword")
        self.assertFalse(missing["found"])

    async def test_embedding_outage_is_told_to_the_model_not_raised(self):
        from app.capabilities.learner.tutor import learning_search_course_transcripts
        from app.knowledge.embedder import EmbeddingError

        async def search(query, source, top_k, namespace):
            raise EmbeddingError("down")

        deps = SimpleNamespace(context=SimpleNamespace(courseId="c1"), search_knowledge=search, client=None,
                               user=support.user("u1"))
        result = await learning_search_course_transcripts(SimpleNamespace(deps=deps), "a")
        self.assertIn("unavailable", result["error"])


if __name__ == "__main__":
    unittest.main()
