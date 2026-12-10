"""Answer metrics questions only through approved queries, each wrapped as a tool; no free-form SQL."""

from typing import Any, Literal

from pydantic_ai import FunctionToolset, RunContext

from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.capabilities.admin.common import has, mfa_missing
from app.core.config import settings
from app.tools.http import LEARNING, ToolHttpError
from app.tools.internal import internal_get


ANALYTICS = "learning.analytics.read.any"
DASHBOARD = "reporting.dashboard.read"
FINANCE = "reporting.finance.read"


async def _reporting(ctx: RunContext[AgentDeps], permission: str, path: str) -> dict[str, Any]:
    if not has(ctx, permission):
        return {"error": f"Needs {permission}; this admin does not have it. Say so."}
    if (blocked := mfa_missing(ctx)) is not None:
        return blocked
    try:
        return await internal_get(settings.REPORTING_SERVICE_BASE_URL, "cinx-reporting-internal", path)
    except ToolHttpError as exc:
        return {"error": exc.for_model()}


async def metrics_platform_overview(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """Active accounts, paid orders and enrollments across the platform (reporting)."""
    return await _reporting(ctx, DASHBOARD, "/internal/reporting/overview")


async def metrics_finance_overview(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """Paid orders and paid revenue (reporting); only for admins with the finance permission."""
    return await _reporting(ctx, FINANCE, "/internal/reporting/finance/overview")


async def metrics_course_statistics(ctx: RunContext[AgentDeps], group_by: Literal["DAY", "WEEK", "MONTH"] = "MONTH",
                                    start_date: str | None = None, end_date: str | None = None) -> dict[str, Any]:
    """Courses created in a range, by status and over time, and the current counts by status (learning).

    Args:
        group_by: Bucket of the time series.
        start_date: ISO date, e.g. 2026-09-01; empty for the default range.
        end_date: ISO date; empty for today.
    """
    try:
        return await ctx.deps.client.request(LEARNING, "GET", "/api/v1/courses/admin/statistics/overview", ctx.deps.user.token,
                                             params={"groupBy": group_by, "startDate": start_date, "endDate": end_date})
    except ToolHttpError as exc:
        return {"error": exc.for_model()}


async def metrics_course_engagement(ctx: RunContext[AgentDeps], course_id: str) -> dict[str, Any]:
    """One course's active learners, learning time, average progress and completion rate (learning).

    Args:
        course_id: The course to look at.
    """
    try:
        return await ctx.deps.client.request(LEARNING, "GET", f"/api/v1/learning/admin/courses/{course_id}/engagement/overview",
                                             ctx.deps.user.token)
    except ToolHttpError as exc:
        return {"error": exc.for_model()}


toolset = FunctionToolset([metrics_platform_overview, metrics_finance_overview, metrics_course_statistics,
                           metrics_course_engagement], id="admin.metrics")

metrics = registry.register(
    Capability(
        id="admin.metrics",
        persona=Persona.ADMIN,
        title="Answer metrics questions",
        description="Platform, course and finance figures, only from the approved metric tools.",
        instructions=(
            "Answer only with numbers these tools return, naming the tool and the period. If a question needs a figure no "
            "tool gives, say which one is missing instead of estimating. Never compute personal data or single out a user. "
            "Keep the units (VND for revenue)."
        ),
        toolset=toolset,
        placements=frozenset({Placement.ADMIN_REPORTS.value}),
        permissions=frozenset({ANALYTICS}),
    )
)
