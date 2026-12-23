import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from pydantic_ai import ModelRetry

from app.capabilities.admin import operations
from app.tools.http import ToolHttpError


def context():
    return SimpleNamespace(deps=SimpleNamespace(ops_connection_errors={}))


class OpsToolsTest(unittest.IsolatedAsyncioTestCase):
    def run_with(self, **mock):
        run = AsyncMock(**mock)
        patcher = patch.object(operations.queries, "run", run)
        patcher.start()
        self.addCleanup(patcher.stop)
        return run

    async def test_health_reads_three_series_and_clamps_the_window(self):
        run = self.run_with(return_value={"series": []})
        result = await operations.ops_service_health(context(), minutes=1)
        self.assertEqual(result["minutes"], 5)
        self.assertEqual(run.await_count, 3)
        self.assertNotIn("error", result)

    async def test_an_unreachable_source_is_asked_once_per_turn(self):
        run = self.run_with(side_effect=ToolHttpError(503, "OBSERVABILITY_UNAVAILABLE", "down", True))
        ctx = context()
        self.assertIn("error", await operations.ops_service_health(ctx))
        calls = run.await_count
        self.assertIn("error", await operations.ops_service_health(ctx))
        self.assertEqual(run.await_count, calls)

    async def test_a_bad_query_does_not_close_the_source(self):
        ctx = context()
        self.run_with(side_effect=ToolHttpError(400, "BAD_QUERY", "no", False))
        self.assertIn("error", await operations.ops_recent_errors(ctx, "learning"))
        self.assertEqual(ctx.deps.ops_connection_errors, {})
        self.run_with(side_effect=ValueError("too wide"))
        self.assertEqual(await operations.ops_recent_errors(ctx, "learning"), {"error": "too wide"})

    async def test_error_lines_are_bounded_and_only_for_known_services(self):
        run = self.run_with(return_value={"lines": []})
        await operations.ops_recent_errors(context(), "learning", minutes=9999, limit=9999)
        self.assertEqual(run.await_args.args[2:], (360, 200))
        with self.assertRaises(ModelRetry):
            await operations.ops_recent_errors(context(), "nope")
