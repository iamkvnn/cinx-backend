import unittest
from unittest.mock import patch

from tests import support


# FakeEmbedder is a bag of words: COMMON shares only stopwords with the queries below, so it is close in meaning
# without a keyword; RARE holds the rare term once among many words, so it is far in meaning but matches the word.
COMMON = "[00:10] là gì là gì là gì vòng lặp"
RARE = "[00:20] chia cho số không sinh ra ZeroDivisionError trong Python khi chương trình chạy phép chia"


class TokenizeTest(unittest.TestCase):
    def test_marks_are_folded_and_bigrams_added(self):
        from app.knowledge.hybrid import tokenize

        self.assertEqual(tokenize("Xử lý lỗi"), ["xu", "ly", "loi", "xu_ly", "ly_loi"])
        self.assertEqual(tokenize("đường"), ["duong"])

    def test_stopwords_and_single_characters_are_not_key_terms(self):
        from app.knowledge.hybrid import key_terms

        self.assertEqual(key_terms("Bài này nói gì về range(5) vậy?"), {"range"})
        self.assertEqual(key_terms("Which lesson explains the khoá?"), set())

    def test_bigrams_of_kept_words_are_key_terms(self):
        from app.knowledge.hybrid import key_terms

        self.assertEqual(key_terms("dữ liệu là gì"), {"du", "lieu", "du_lieu"})

    def test_a_word_in_most_passages_is_not_a_keyword_match_but_a_rare_one_is(self):
        from app.knowledge.hybrid import keyword_ranking

        rows = [(i, f"transcript:c1:l{i}:t1", f"Bài {i}", None, f"[00:0{i}] chương trình số {i} chạy vòng lặp")
                for i in range(1, 9)]
        rows.append((9, "transcript:c1:l9:t1", "Bài 9", None, "[00:09] chương trình ném ZeroDivisionError"))
        self.assertEqual(keyword_ranking("chương trình là gì", rows), [])
        self.assertEqual(keyword_ranking("chương trình ném ZeroDivisionError", rows), [9])

    def test_in_a_course_of_a_few_passages_a_word_in_two_still_counts(self):
        from app.knowledge.hybrid import keyword_ranking

        rows = [(1, "transcript:c1:l1:t1", "Bài 1", None, "[00:01] decorator bọc hàm"),
                (2, "transcript:c1:l2:t1", "Bài 2", None, "[00:02] decorator có tham số"),
                (3, "transcript:c1:l3:t1", "Bài 3", None, "[00:03] vòng lặp for")]
        self.assertEqual(sorted(keyword_ranking("decorator", rows)), [1, 2])

    def test_fusion_puts_a_top_keyword_hit_above_a_second_dense_hit(self):
        from app.knowledge.hybrid import fuse

        # 1/61 (keyword first) + nothing beats 1/62 (dense second); in both lists beats either alone
        self.assertEqual(fuse([[1, 2], [3]]), [1, 3, 2])
        self.assertEqual(fuse([[1, 2], [2]])[0], 2)


class HybridSearchTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.embedder = support.FakeEmbedder()

    async def put(self, course, lesson, track, pieces, title=None):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            await KnowledgeService(db, self.embedder).write_embedded(
                document_id=f"transcript:{course}:{lesson}:{track}", source_type="TRANSCRIPT", title=title or f"Bài {lesson}",
                source_url=None, namespace=course, content_hash=None, pieces=pieces,
                vectors=await self.embedder.embed(pieces))
            await db.commit()

    async def search(self, query, course="c1", top_k=5, floor=0.5):
        from app.core.config import settings
        from app.knowledge.service import KnowledgeService

        with patch.object(settings, "TRANSCRIPT_MIN_SCORE", floor):
            async with self.sessions() as db:
                return await KnowledgeService(db, self.embedder).search(query, "TRANSCRIPT", top_k, course)

    async def test_a_keyword_only_passage_is_fused_above_a_closer_one(self):
        await self.put("c1", "l1", "t1", [COMMON, RARE])
        found = await self.search("ZeroDivisionError là gì")
        self.assertEqual([(p.content, p.matched_by) for p in found], [(RARE, "keyword"), (COMMON, "vector")])
        self.assertLess(found[0].score, 0.5)
        self.assertEqual([p.content for p in await self.search("ZeroDivisionError là gì", top_k=1)], [RARE])

    async def test_below_the_floor_without_a_keyword_is_dropped(self):
        await self.put("c1", "l1", "t1", [COMMON, RARE])
        self.assertEqual([p.content for p in await self.search("ZeroDivisionError là gì", floor=0.99)], [RARE])
        # nothing close and no word in common: the course does not cover it
        self.assertEqual(await self.search("nấu phở bò ngon"), [])

    async def test_close_and_keyword_is_both(self):
        await self.put("c1", "l1", "t1", ["[00:05] vòng lặp for đi qua danh sách"])
        found = await self.search("vòng lặp for")
        self.assertEqual(found[0].matched_by, "both")

    async def test_keyword_match_ignores_marks(self):
        await self.put("c1", "l1", "t1", ["[00:05] RestControllerAdvice gom xử lý lỗi ở một chỗ cho mọi controller"])
        found = await self.search("xu ly loi", floor=0.99)
        self.assertEqual([p.matched_by for p in found], ["keyword"])

    async def test_the_same_moment_in_two_language_tracks_is_returned_once(self):
        await self.put("c1", "l1", "vi", ["[00:20] ZeroDivisionError khi chia cho không"])
        await self.put("c1", "l1", "en", ["[00:20] ZeroDivisionError when dividing by zero"])
        await self.put("c1", "l2", "vi", ["[00:20] ZeroDivisionError ở bài sau"])
        found = await self.search("ZeroDivisionError")
        self.assertEqual(sorted(p.document_id.split(":")[2] for p in found), ["l1", "l2"])

    async def test_another_course_is_never_searched(self):
        await self.put("c1", "l1", "t1", [COMMON])
        await self.put("c2", "l9", "t1", [RARE])
        found = await self.search("ZeroDivisionError là gì")
        self.assertEqual({p.document_id.split(":")[1] for p in found}, {"c1"})
        self.assertNotIn(RARE, [p.content for p in found])

    async def test_policy_search_keeps_its_own_floor_and_no_match_label(self):
        from app.knowledge.service import KnowledgeService

        async with self.sessions() as db:
            await KnowledgeService(db, self.embedder).replace_document(
                document_id="refund", source_type="POLICY", title="Hoàn tiền", content="Hoàn tiền trong 7 ngày.",
                source_url=None, version=1, published_at=None)
            await db.commit()
        async with self.sessions() as db:
            found = await KnowledgeService(db, self.embedder).search("hoàn tiền", "POLICY", 5)
        self.assertEqual([(p.document_id, p.matched_by) for p in found], [("refund", None)])


if __name__ == "__main__":
    unittest.main()
