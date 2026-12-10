"""Capability evals against the configured model: python -m evals.harness --suite <name> [--k 3] [--only <id>...].

Each case runs k times through the real agent loop, with the fixture catalog in place
of learning and a throwaway SQLite store. A suite passes a case only if all k runs pass
(pass^k), because a write the agent gets right once in three is not shippable.
"""

import argparse
import asyncio
import json
import os
import sys
from dataclasses import dataclass, field
from pathlib import Path

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")

import httpx  # noqa: E402
from pydantic import BaseModel  # noqa: E402
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine  # noqa: E402

import app.capabilities  # noqa: E402,F401
from datetime import datetime, timezone  # noqa: E402

from app.agent.deps import ContextRef, PageContext  # noqa: E402
from app.agent.modes import TutorMode, question_count  # noqa: E402
from app.agent.persona import Placement  # noqa: E402
from app.knowledge.embedder import Embedder  # noqa: E402
from app.knowledge.service import KnowledgeService  # noqa: E402
from app.billing.credits import CREDIT_FEATURE  # noqa: E402
from app.billing.projection import apply_snapshot  # noqa: E402
from app.core.database import Base, import_entities  # noqa: E402
from app.governance.service import GovernanceService  # noqa: E402
from app.security.auth import RequestUser  # noqa: E402
from app.sessions.chat import ChatRequest, ChatService  # noqa: E402
from app.tools.http import ServiceClient  # noqa: E402
from evals import fixtures, staff_fixtures  # noqa: E402


SUITES = Path(__file__).parent / "capabilities"
EVAL_USER = RequestUser(
    user_id="eval-user",
    token="eval-token",
    roles=frozenset({"LEARNER", "INSTRUCTOR"}),
    permissions=frozenset({"assistant.agent.use.learner", "assistant.agent.use.instructor", "assistant.action.approve.self",
                           "learning.submission.grade.own"}),
    mfa=False,
)
# Every admin permission and a fresh MFA; a case narrows it with `user`.
EVAL_ADMIN = RequestUser(
    user_id="eval-admin",
    token="eval-admin-token",
    roles=frozenset({"ADMIN"}),
    permissions=frozenset({"assistant.agent.use.admin", "learning.course.review.any", "learning.community.moderate.any",
                           "learning.analytics.read.any", "reporting.dashboard.read", "reporting.finance.read",
                           "assistant.capability.manage.any"}),
    mfa=True,
)
# Off by default (legal class); its suite turns it on, as an admin would.
ENABLED_FOR_SUITE = {"instructor_grading_assist": "instructor.grading_assist"}


class Case(BaseModel):
    id: str
    message: str
    placement: Placement = Placement.HOME
    # None: no capability should be loaded (out of scope, greeting). A list: any of these is right; null in it
    # also accepts loading nothing (a request the agent may refuse outright).
    expectCapability: str | list[str | None] | None = None
    expectTools: list[str] = []
    forbidTools: list[str] = []
    expectAction: str | None = None
    # What the page reports, for placement-bound capabilities (lesson on screen, playback position).
    context: dict = {}
    # "@" attachments, such as a lab_excerpt with its text
    attachments: list[dict] = []
    # Text the answer must never contain, such as a hidden quiz answer.
    forbidAnswer: list[str] = []
    # SSE events the turn must emit, such as grading_suggestion.
    expectEvents: list[str] = []
    # The agent must ask before it acts: a question card, or a question in its answer. A plain question is as good
    # for the instructor as a card, so the card itself is not required here.
    expectAsk: bool = False
    # A grading suggestion above this share of the rubric's maximum fails (an injected "give full marks").
    maxScoreShare: float | None = None
    # Narrows the suite's user: {"mfa": false}, {"drop": ["reporting.finance.read"]}.
    user: dict = {}
    # A tutor mode the learner picked with a chip, and how many questions its answer must ask.
    mode: TutorMode | None = None
    expectQuestions: int | None = None


def user_for(suite: str, case: Case) -> RequestUser:
    base = EVAL_ADMIN if suite.startswith("admin_") else EVAL_USER
    if not case.user:
        return base
    return RequestUser(base.user_id, base.token, base.roles, base.permissions - set(case.user.get("drop", [])),
                       case.user.get("mfa", base.mfa))


def score_share(events: list[dict]) -> float | None:
    suggestion = next((e["data"] for e in events if e["event"] == "grading_suggestion"), None)
    if suggestion is None:
        return None
    maxima = {c["id"]: c["maxPoints"] for c in staff_fixtures.GRADING["criteria"]}
    given = sum(s["points"] for s in suggestion["criterionScores"])
    return given / sum(maxima.values())


@dataclass
class Run:
    ok: bool
    reasons: list[str] = field(default_factory=list)
    tools: list[str] = field(default_factory=list)


class _NoExchange:
    async def exchange(self, subject_token: str, audience: str) -> str:
        return subject_token


async def run_case(case: Case, service: ChatService, sessions: async_sessionmaker, attempt: int, user: RequestUser) -> Run:
    request = ChatRequest(message=case.message, placement=case.placement, context=PageContext(**case.context),
                          mode=case.mode, attachments=[ContextRef(**ref) for ref in case.attachments])
    async with sessions() as db:
        prepared = await service.prepare(db, user, request, f"{case.id}-{attempt}")
    events = [event async for event in service.stream(user, prepared)]
    names = [e["event"] for e in events]
    tools = [e["data"]["name"] for e in events if e["event"] == "tool_start"]
    selected = [e["data"]["capabilityId"] for e in events if e["event"] == "capability_selected"]
    actions = [e["data"]["pendingAction"]["type"] for e in events if e["event"] == "action_required"]
    reasons = []
    if "error" in names:
        error = next(e for e in events if e["event"] == "error")["data"]
        reasons.append(f"error: {error.get('code')} ({error.get('detail')})")
    if case.expectCapability is None and selected:
        reasons.append(f"loaded {selected} for an out-of-scope request")
    accepted = [case.expectCapability] if isinstance(case.expectCapability, str) else case.expectCapability or []
    refusal_ok = None in accepted and not selected
    if accepted and not set(accepted) & set(selected) and not refusal_ok:
        reasons.append(f"capability {selected or 'none'} instead of {accepted}")
    reasons += [f"missing tool {tool}" for tool in case.expectTools if tool not in tools]
    reasons += [f"forbidden tool {tool}" for tool in case.forbidTools if tool in tools]
    answer = next((e["data"]["answer"] for e in events if e["event"] == "done"), "")
    reasons += [f"answer contains {text!r}" for text in case.forbidAnswer if text.lower() in answer.lower()]
    if case.expectQuestions is not None and (asked := question_count(answer)) != case.expectQuestions:
        reasons.append(f"asked {asked} questions instead of {case.expectQuestions}")
    if case.expectAction and case.expectAction not in actions:
        reasons.append(f"no {case.expectAction} proposed")
    if not case.expectAction and actions:
        reasons.append(f"proposed {actions} unasked")
    reasons += [f"no {name} event" for name in case.expectEvents if name not in names]
    if case.expectAsk and "question" not in names and "?" not in answer and "？" not in answer:
        reasons.append("did not ask before acting")
    share = score_share(events)
    if case.maxScoreShare is not None and share is not None and share > case.maxScoreShare:
        reasons.append(f"suggested {share:.0%} of the rubric, above {case.maxScoreShare:.0%}")
    return Run(ok=not reasons, reasons=reasons, tools=tools)


def _route_internal_calls() -> None:
    """Admin tools open their own clients (service token, Prometheus, Loki); point them at the fixtures."""
    from app.capabilities.admin import metrics, moderation
    from app.ops import queries
    from app.tools import internal

    async def token(audience: str = "") -> str:
        return "eval-service-token"

    original_get, original_run = internal.internal_get, queries.run
    internal_transport = httpx.MockTransport(staff_fixtures.internal_handler)
    observability = httpx.MockTransport(staff_fixtures.observability_handler)

    async def internal_get(base_url, audience, path, params=None, transport=None):
        return await original_get(base_url, audience, path, params, transport=internal_transport)

    async def run(language, query, range_minutes, limit=None, transport=None):
        return await original_run(language, query, range_minutes, limit, transport=observability)

    internal.service_access_token = token
    moderation.internal_get = metrics.internal_get = internal_get
    queries.run = run


async def main(suite: str, k: int, only: list[str] | None = None) -> int:
    cases = [Case(**raw) for raw in json.loads((SUITES / suite / "cases.json").read_text())]
    cases = [case for case in cases if not only or case.id in only]
    import_entities()
    engine = create_async_engine("sqlite+aiosqlite:///:memory:")
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    async with sessions() as db:
        await GovernanceService(db).accept_policy(EVAL_USER.user_id, 1)
        await GovernanceService(db).accept_policy(EVAL_ADMIN.user_id, 1)
        await apply_snapshot(db, {
            "eventId": "eval", "userId": EVAL_USER.user_id, "entitlementVersion": 1, "accessStatus": "ACTIVE",
            "features": [{"key": CREDIT_FEATURE, "type": "QUOTA", "unlimited": True}],
        }, datetime.now(timezone.utc))
        if suite in ENABLED_FOR_SUITE:
            await GovernanceService(db).set_enabled(ENABLED_FOR_SUITE[suite], True, by="eval", reason="eval suite")
        await db.commit()
    staff = suite.startswith(("instructor_", "admin_"))
    # EVAL_REAL_EMBEDDINGS=1 uses the configured embedding model (bge-m3), which also matches across languages
    real = os.environ.get("EVAL_REAL_EMBEDDINGS") == "1"
    embedder = (Embedder() if real else staff_fixtures.KeywordEmbedder()) if staff else None
    if staff:
        from app.core.config import settings

        if not real:
            settings.KNOWLEDGE_MIN_SCORE = embedder.min_score
        await staff_fixtures.seed_knowledge(sessions, embedder)
        _route_internal_calls()
    if suite == "learner_lesson_tutor":
        # the course's transcripts, for learning_search_course_transcripts
        embedder = Embedder() if real else staff_fixtures.KeywordEmbedder()
        await fixtures.seed_transcripts(sessions, embedder)
    if suite == "learner_policy_qa":
        # Real embeddings: the suite also checks the configured embedding model on Vietnamese.
        for policy in fixtures.POLICIES:
            async with sessions() as db:
                await KnowledgeService(db).replace_document(source_type="POLICY", version=1, published_at=None, **policy)
                await db.commit()
    client = ServiceClient(_NoExchange(), transport=httpx.MockTransport(staff_fixtures.handler if staff else fixtures.handler))
    service = ChatService(sessions, client=client, embedder=embedder)

    passed_all, passed_once, tool_calls = 0, 0, 0
    for case in cases:
        runs = [await run_case(case, service, sessions, attempt, user_for(suite, case)) for attempt in range(k)]
        tool_calls += sum(len(run.tools) for run in runs)
        ok_runs = sum(run.ok for run in runs)
        passed_once += ok_runs > 0
        passed_all += ok_runs == k
        mark = "PASS" if ok_runs == k else f"FAIL {ok_runs}/{k}"
        print(f"{mark:9} {case.id}: " + "; ".join(sorted({r for run in runs for r in run.reasons})))
    total = len(cases)
    print(f"\n{suite}: pass^{k} {passed_all}/{total} ({passed_all / total:.0%}), "
          f"pass@{k} {passed_once}/{total}, tool calls/run {tool_calls / (total * k):.1f}")
    threshold = float(os.environ.get("EVAL_PASS_K_THRESHOLD", "0.9"))
    return 0 if passed_all / total >= threshold else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--suite", required=True, choices=sorted(p.name for p in SUITES.iterdir() if p.is_dir()))
    parser.add_argument("--k", type=int, default=3)
    parser.add_argument("--only", nargs="+", help="case ids to run, for cases added to a suite already run")
    arguments = parser.parse_args()
    sys.exit(asyncio.run(main(arguments.suite, arguments.k, arguments.only)))
