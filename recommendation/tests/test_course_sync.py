import unittest
from unittest.mock import Mock

from app.models.events import CoursePayload
from app.services.sync_service import SyncService


def _service():
    service = SyncService.__new__(SyncService)
    service.course_repo = Mock()
    service.course_repo.get.return_value = None
    service.course_repo.upsert.return_value = True
    return service


class CourseSyncInstructorTest(unittest.TestCase):
    def test_nullable_subscription_flag_is_treated_as_purchase_only(self):
        service = _service()
        payload = CoursePayload(id="c1", title="T", status="PUBLISHED", isInSubscription=None)
        service.handle_course_upsert(payload)
        saved = service.course_repo.upsert.call_args.args[0]
        self.assertFalse(saved["is_in_subscription"])
        self.assertEqual(saved["access_model"], "PURCHASE_ONLY")

    def test_an_event_with_an_instructor_stores_it(self):
        service = _service()
        service.handle_course_upsert(CoursePayload(id="c1", title="T", status="PUBLISHED",
                                                   instructor={"id": "i1", "name": "An"}))
        data = service.course_repo.upsert.call_args.args[0]
        self.assertEqual((data["instructor_id"], data["instructor_name"]), ("i1", "An"))

    def test_a_counter_update_without_an_instructor_leaves_the_stored_one(self):
        service = _service()
        service.handle_course_upsert(CoursePayload(id="c1", title="T", status="PUBLISHED", rating=4.5, enrollmentCount=7))
        data = service.course_repo.upsert.call_args.args[0]
        self.assertNotIn("instructor_id", data)
        self.assertNotIn("instructor_name", data)
        self.assertEqual((data["rating"], data["enrollment_count"]), (4.5, 7))


if __name__ == "__main__":
    unittest.main()
