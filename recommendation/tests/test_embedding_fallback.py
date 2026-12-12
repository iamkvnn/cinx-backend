import unittest
from unittest import mock

from openai import OpenAIError
from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session

from app.agent.services import course_search
from app.agent.services.course_search import CourseSearchService
from app.core.database import Base
from app.entities.course import Course
from app.entities.course_chunk import CourseChunk
from app.entities.knowledge import KnowledgeChunk, KnowledgeDocument
from app.repositories import course_repository
from app.services import embedding_model, rag_index


def _unreachable(*_args, **_kwargs):
    raise OpenAIError("embedding server unreachable")


class EmbeddingFallbackTest(unittest.TestCase):
    def setUp(self):
        engine = create_engine("sqlite://")
        Base.metadata.create_all(engine, tables=[Course.__table__, CourseChunk.__table__,
                                                 KnowledgeDocument.__table__, KnowledgeChunk.__table__])
        self.db = Session(engine)
        self.addCleanup(self.db.close)
        rag_index._embedding_dimension.cache_clear()

    def test_search_answers_by_keyword_when_the_query_cannot_be_embedded(self):
        self.db.add(Course(id="c1", title="React", status="PUBLISHED", price=1.0))
        self.db.commit()
        with mock.patch.object(course_search, "embed_query", side_effect=_unreachable), \
                mock.patch.object(course_search.lexical_course_index, "search", return_value=[("c1", 2.0)]):
            results, _, _, matched = CourseSearchService(self.db).search("react")

        self.assertTrue(matched)
        self.assertEqual([(r["courseId"], r["matchedBy"]) for r in results], [("c1", ["keyword"])])

    def test_a_query_gets_one_short_attempt(self):
        client = mock.Mock()
        client.with_options.return_value.embeddings.create.return_value.data = [mock.Mock(index=0, embedding=[1.0])]
        with mock.patch.object(embedding_model, "get_embedding_client", return_value=client):
            vectors = embedding_model.embed_texts(["react"], is_query=True)

        self.assertEqual(vectors, [[1.0]])
        client.with_options.assert_called_once_with(max_retries=0, timeout=embedding_model.QUERY_TIMEOUT_SECONDS)

    def test_a_rebuild_keeps_the_stored_vectors_when_nothing_can_be_embedded(self):
        self.db.add_all([
            CourseChunk(id="k1", course_id="c1", content="a", lesson_ids=["l1"], embedding=[1.0, 0.0]),
            CourseChunk(id="k2", course_id="c2", content="b", lesson_ids=[], embedding=[]),
        ])
        self.db.commit()
        index = rag_index.RAGIndex()
        with mock.patch.object(rag_index, "embed_documents", side_effect=_unreachable):
            index.rebuild(self.db)

        self.assertEqual([chunk.id for chunk, _ in index.search([1.0, 0.0], 5, source_type="course")], ["k1"])
        self.assertEqual(index.course_for_lesson("l1"), "c1")

    def test_a_course_is_saved_without_vectors_when_it_cannot_be_embedded(self):
        repository = course_repository.CourseRepository(self.db)
        with mock.patch.object(course_repository, "embed_documents", side_effect=_unreachable):
            changed = repository._upsert_course_chunks("c1", "React", "Basics", [])
        self.db.commit()

        self.assertTrue(changed)
        self.assertEqual([c.embedding for c in self.db.execute(select(CourseChunk)).scalars()], [[]])
