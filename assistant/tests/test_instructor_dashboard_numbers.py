import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "ok", "data": data})


class DashboardNumbersTest(unittest.IsolatedAsyncioTestCase):
    async def _run(self, course_id):
        from app.agent.deps import PageContext
        from app.capabilities.instructor.insights import instructor_dashboard_numbers
        from app.tools.http import ServiceClient

        seen = []

        def handler(request):
            seen.append((request.url.path, dict(request.url.params)))
            path = request.url.path
            if path.endswith("/overview"):
                return ok({"newLearners": 15, "newLearnersPrevious": 17, "totalLearners": 51, "rating": 4.3, "waiting": 20,
                           "overdue": 8, "unrepliedReviews": 13, "newLearnersByDay": [{"date": "2026-12-01", "count": 1}]})
            if path.endswith("/inbox/summary"):
                return ok({"waiting": 34, "overdue": 33, "pendingCertificates": 2, "courses": 6})
            return ok({"gross": 14300000, "fee": 4300000, "net": 10000000, "feePercent": 30, "previousGross": 1, "orders": 9,
                       "byDay": [{"date": "2026-12-01", "gross": 1, "net": 1}], "byCourse": []})

        client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))
        ctx = SimpleNamespace(deps=SimpleNamespace(user=support.user("i1"), client=client, context=PageContext(courseId=course_id)))
        return await instructor_dashboard_numbers(ctx, 30), seen

    # TC-AI-09-02
    async def test_numbers_come_from_the_three_dashboard_endpoints_without_the_daily_series(self):
        result, seen = await self._run("c1")
        self.assertEqual(result["overview"]["newLearners"], 15)
        self.assertEqual(result["inbox"]["pendingCertificates"], 2)
        self.assertEqual(result["revenue"]["net"], 10000000)
        self.assertNotIn("newLearnersByDay", result["overview"])
        self.assertNotIn("byDay", result["revenue"])
        by_path = {path: params for path, params in seen}
        self.assertEqual(by_path["/api/v1/learning/instructor/overview"]["courseId"], "c1")
        self.assertEqual(by_path["/api/v1/orders/instructor/revenue"]["groupBy"], "DAY")

    async def test_without_a_course_on_screen_the_figures_are_for_every_course(self):
        _, seen = await self._run(None)
        overview = [params for path, params in seen if path.endswith("/overview")][0]
        self.assertNotIn("courseId", overview)


if __name__ == "__main__":
    unittest.main()
