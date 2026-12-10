import unittest
from datetime import datetime, timedelta
from unittest import mock

from sqlalchemy import create_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.agent.services import course_search
from app.agent.services.course_search import CourseSearchService
from app.core.database import Base
from app.entities.course import Course
from app.repositories.course_repository import CourseRepository
from app.services.hybrid import RecommendationService

NOW = datetime(2026, 6, 1, 12, 0, 0)


def _python_score(course: Course) -> float:
    """The popularity score as the service computed it in memory before the SQL version."""
    freshness = 0
    if course.created_at:
        age_days = max((NOW - course.created_at).days, 0)
        freshness = max(0, 30 - min(age_days, 30)) / 30 * 10
    return min((course.rating or 0.0) / 5.0, 1.0) * 60 + min((course.enrollment_count or 0) / 1000.0, 1.0) * 30 + freshness


def _course(course_id, **fields):
    defaults = dict(title=course_id, status="PUBLISHED", rating=4.0, enrollment_count=10, created_at=datetime(2025, 1, 1))
    defaults.update(fields)
    return Course(id=course_id, **defaults)


class TopPopularTest(unittest.TestCase):
    def setUp(self):
        engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
        Base.metadata.create_all(engine, tables=[Course.__table__])
        self.db = Session(engine)
        self.courses = [
            _course("a", rating=5.0, enrollment_count=2000),
            _course("b", rating=4.2, enrollment_count=300, created_at=NOW - timedelta(days=3, hours=5)),
            _course("c", rating=None, enrollment_count=0, created_at=None),
            _course("d", rating=3.0, enrollment_count=999, created_at=NOW - timedelta(days=29, hours=23)),
            _course("e", rating=4.9, enrollment_count=1000, created_at=NOW - timedelta(days=45)),
            _course("f", rating=4.9, enrollment_count=1000, status="ARCHIVED"),
            _course("g", rating=4.0, enrollment_count=0, created_at=NOW),
        ]
        self.db.add_all(self.courses)
        self.db.commit()
        self.addCleanup(self.db.close)

    def test_the_sql_score_matches_the_in_memory_formula_and_order(self):
        published = [c for c in self.courses if c.status == "PUBLISHED"]
        expected = sorted(published, key=lambda c: (-_python_score(c), c.id))
        got = CourseRepository(self.db).top_popular(10, set(), NOW)
        self.assertEqual([c.id for c, _ in got], [c.id for c in expected])
        for course, score in got:
            self.assertAlmostEqual(score, _python_score(course), places=6)

    def test_the_cut_and_the_exclusions_happen_in_sql(self):
        got = CourseRepository(self.db).top_popular(2, {"a"}, NOW)
        self.assertEqual([c.id for c, _ in got], ["e", "b"])

    def test_the_fallback_wraps_them_as_popular_picks(self):
        service = RecommendationService.__new__(RecommendationService)
        service.course_repo = CourseRepository(self.db)
        picks = service._fallback_popular(1, set())
        self.assertEqual([(p.course.id, p.source, p.reason) for p in picks], [("a", "POPULAR_FALLBACK", "POPULAR")])


class RerankCacheTest(unittest.TestCase):
    def setUp(self):
        course_search._rerank_cache.clear()
        self.addCleanup(course_search._rerank_cache.clear)

    def test_the_same_prompt_is_answered_once(self):
        course_search._store_rerank("p", {"courseIds": ["c1"]})
        self.assertEqual(course_search._cached_rerank("p"), {"courseIds": ["c1"]})
        self.assertIsNone(course_search._cached_rerank("another prompt"))

    def test_an_answer_expires(self):
        course_search._store_rerank("p", {"courseIds": []})
        with mock.patch.object(course_search.time, "monotonic", return_value=1e12):
            self.assertIsNone(course_search._cached_rerank("p"))

    def test_the_cache_can_be_switched_off(self):
        with mock.patch.object(course_search.settings, "AGENT_SEARCH_RERANK_CACHE_SECONDS", 0):
            course_search._store_rerank("p", {"courseIds": []})
        self.assertIsNone(course_search._cached_rerank("p"))

    def test_the_oldest_entry_goes_first(self):
        for i in range(course_search.RERANK_CACHE_SIZE + 1):
            course_search._store_rerank(f"p{i}", {"i": i})
        self.assertIsNone(course_search._cached_rerank("p0"))
        self.assertEqual(course_search._cached_rerank("p1"), {"i": 1})


if __name__ == "__main__":
    unittest.main()
