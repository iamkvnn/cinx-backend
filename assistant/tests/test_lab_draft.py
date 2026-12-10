import json
import unittest
import unittest.mock
from pathlib import Path

import httpx

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

import yaml
from fastapi import FastAPI
from pydantic_ai.messages import ModelResponse, TextPart, UserPromptPart
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.usage import RequestUsage
from sqlalchemy import select

from app.actions.entities import PendingAction
from app.agent.registry import Persona, registry
from app.api import lab_drafts as lab_api
from app.billing.entities import CreditCounter, CreditReservation
from app.core.database import get_db
from app.core.problem import ProblemDetailException, problem_detail_exception_handler, validation_exception_handler
from app.governance.service import GovernanceService
from app.lab_drafts.catalog import RUNTIMES, VALUE_TYPES
from app.lab_drafts.entities import LabDraft
from app.lab_drafts.service import LAB_DRAFT_CAPABILITY, LabDraftService, produce_draft
from app.lab_drafts.validation import DraftOutput, literal_error
from app.security.auth import current_user
from app.tools.http import ServiceClient
from fastapi.exceptions import RequestValidationError


INSTRUCTOR = frozenset({"assistant.agent.use.instructor"})
CONTRACT = Path(__file__).resolve().parents[2] / "contracts" / "labs" / "cinx-lab-runtimes.yaml"

STATEMENT = "## Đề bài\nTìm hai số có tổng bằng target.\n### Đầu vào\nnums, target\n### Đầu ra\nChỉ số\n### Ví dụ\n[2,7] 9 -> [0,1]"
PY_FUNCTION = "class Solution:\n    def twoSum(self, nums: List[int], target: int) -> List[int]:\n        return [0, 1]\n"
PY_PROGRAM = "n = int(input())\n# BEGIN SOLUTION\nprint(n * 2)\n# END SOLUTION\n"
SIGNATURE = {"functionName": "twoSum", "params": [{"name": "nums", "type": "int[]"}, {"name": "target", "type": "int"}],
             "returnType": "int[]"}


def function_cases(count: int = 7) -> list[dict]:
    return [{"name": f"Test {i}", "input": f"[{i},2,3]\n{i + 5}", "visible": False} for i in range(1, count + 1)]


def function_draft(**changes) -> dict:
    return {"signature": SIGNATURE, "statement": STATEMENT, "solutionCode": PY_FUNCTION, "cases": function_cases(),
            "hints": ["Dùng bảng băm.", "Duyệt một lần."], **changes}


def program_draft(**changes) -> dict:
    cases = [{"name": f"Test {i}", "input": f"{i}\n", "visible": False} for i in range(1, 7)]
    return {"signature": None, "statement": STATEMENT, "solutionCode": PY_PROGRAM, "cases": cases,
            "hints": ["Đọc n.", "Nhân đôi."], **changes}


def writer(answers: list[dict]) -> tuple[FunctionModel, list[str]]:
    """Answers each call with the next draft and a fixed usage (1500 in, 500 out: 4 credits)."""
    prompts: list[str] = []

    async def respond(messages, info: AgentInfo) -> ModelResponse:
        prompts.append("".join(p.content for m in messages for p in m.parts if isinstance(p, UserPromptPart)))
        return ModelResponse(parts=[TextPart(json.dumps(answers.pop(0), ensure_ascii=False))],
                             usage=RequestUsage(input_tokens=1500, output_tokens=500))

    return FunctionModel(function=respond, model_name="lab-writer"), prompts


class FakeLearning:
    """Only the course editor check: a draft must never reach anything else."""

    def __init__(self):
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        if request.url.path == "/api/v1/learning/instructor/courses/c1":
            return httpx.Response(200, json={"success": True, "message": "", "data": {"id": "c1"}})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no"})


class LabDraftTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.learning = FakeLearning()
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(self.learning))
        self.owner = support.user("i1", INSTRUCTOR)
        await support.grant_credits(self.sessions, "i1", limit=100)

    async def create(self, runtime="python-3.12", mode="FUNCTION", user=None, course="c1") -> LabDraft:
        async with self.sessions() as db:
            return await LabDraftService(db, self.client).create(user or self.owner, course, "l1", "Two sum", runtime, mode)

    async def produce(self, draft: LabDraft, model: FunctionModel) -> str:
        return await produce_draft(self.sessions, draft.id, lambda tier: model)

    async def row(self, draft: LabDraft) -> LabDraft:
        async with self.sessions() as db:
            return await db.get(LabDraft, draft.id)

    async def rows(self, entity) -> list:
        async with self.sessions() as db:
            return list((await db.scalars(select(entity))).all())

    async def test_a_function_proposal_has_the_shape_of_the_web_type_and_charges_credits(self):
        draft = await self.create()
        self.assertEqual(draft.status, "QUEUED")
        model, prompts = writer([function_draft()])
        self.assertEqual(await self.produce(draft, model), "passed")
        saved = await self.row(draft)
        self.assertEqual((saved.status, saved.error, saved.credits, saved.model), ("PASSED", None, 4, "lab-writer"))
        body = lab_api._view(saved)
        self.assertEqual(set(body), {"id", "status", "mode", "runtimeId", "signature", "statement", "solutionCode", "cases",
                                     "hints", "courseId", "lessonId", "error", "reason", "createdAt"})
        self.assertEqual((body["mode"], body["runtimeId"], body["signature"]), ("FUNCTION", "python-3.12", SIGNATURE))
        self.assertEqual(body["solutionCode"], PY_FUNCTION.strip("\n"))
        self.assertEqual([c["visible"] for c in body["cases"]], [True] * 3 + [False] * 4)
        self.assertEqual(set(body["cases"][0]), {"name", "input", "visible"})
        self.assertEqual(len(body["hints"]), 2)
        self.assertIn("class Solution", prompts[0])
        # ceil((1500 x 1 + 500 x 4) / 1000) = 4, and the hold is settled
        counter = (await self.rows(CreditCounter))[0]
        self.assertEqual((counter.used, counter.reserved), (4, 0))
        [hold] = await self.rows(CreditReservation)
        self.assertEqual((hold.status, hold.charged), ("SETTLED", 4))

    async def test_a_bad_case_is_retried_once_with_the_reason_and_both_calls_are_charged(self):
        draft = await self.create()
        bad = function_cases()
        bad[3]["input"] = "[1,2,3]"
        model, prompts = writer([function_draft(cases=bad), function_draft()])
        self.assertEqual(await self.produce(draft, model), "passed")
        self.assertEqual(len(prompts), 2)
        self.assertNotIn("rejected", prompts[0])
        self.assertIn("rejected", prompts[1])
        self.assertIn("case 4: 1 input lines for 2 parameters", prompts[1])
        # ceil((3000 x 1 + 1000 x 4) / 1000): the two calls are summed, then rounded once
        self.assertEqual((await self.row(draft)).credits, 7)

    async def test_two_bad_proposals_fail_with_the_reason_and_make_no_third_call(self):
        draft = await self.create()
        bad = function_cases()
        bad[0]["input"] = "[1.5,2]\n3"
        model, prompts = writer([function_draft(cases=bad), function_draft(cases=bad), function_draft()])
        self.assertEqual(await self.produce(draft, model), "failed")
        saved = await self.row(draft)
        self.assertEqual((saved.status, saved.error, saved.payload, len(prompts)), ("FAILED", "VALIDATION_FAILED", None, 2))
        self.assertIn("case 1: nums (int[]) elements must be int", saved.reason)
        self.assertEqual(lab_api._view(saved)["solutionCode"], "")

    async def test_a_reply_that_is_not_the_shape_counts_as_a_rejection(self):
        draft = await self.create()
        model, prompts = writer([{"oops": True}, function_draft()])
        self.assertEqual(await self.produce(draft, model), "passed")
        self.assertIn("not a JSON object", prompts[1])

    async def test_nothing_is_written_anywhere(self):
        draft = await self.create()
        before = len(self.learning.requests)
        model, _ = writer([function_draft()])
        await self.produce(draft, model)
        # only the course editor check, a GET, happened; the job itself calls no service
        self.assertEqual([(r.method, r.url.path) for r in self.learning.requests],
                         [("GET", "/api/v1/learning/instructor/courses/c1")])
        self.assertEqual(len(self.learning.requests), before)
        self.assertEqual(await self.rows(PendingAction), [])

    async def test_a_program_proposal_marks_the_part_learners_write(self):
        draft = await self.create(mode="PROGRAM")
        model, prompts = writer([program_draft()])
        self.assertEqual(await self.produce(draft, model), "passed")
        body = lab_api._view(await self.row(draft))
        self.assertEqual((body["mode"], body["signature"]), ("PROGRAM", None))
        self.assertIn("# BEGIN SOLUTION", body["solutionCode"])
        self.assertIn("# END SOLUTION", body["solutionCode"])
        self.assertIn("# BEGIN SOLUTION / # END SOLUTION", prompts[0])

    async def test_a_program_without_markers_is_rejected(self):
        draft = await self.create(mode="PROGRAM")
        model, _ = writer([program_draft(solutionCode="print(1)"), program_draft(solutionCode="print(1)")])
        self.assertEqual(await self.produce(draft, model), "failed")
        self.assertIn("BEGIN SOLUTION", (await self.row(draft)).reason)

    async def test_sql_markers_use_two_dashes(self):
        draft = await self.create(runtime="postgres-16", mode="PROGRAM")
        sql = "-- BEGIN SOLUTION\nSELECT 1;\n-- END SOLUTION"
        cases = [{"name": "", "input": "", "visible": True} for _ in range(6)]
        model, _ = writer([program_draft(solutionCode=sql, cases=cases)])
        self.assertEqual(await self.produce(draft, model), "passed")
        self.assertEqual((await self.row(draft)).payload["cases"][0]["name"], "Test 1")

    async def test_the_job_fails_when_credits_run_out_before_it_starts(self):
        draft = await self.create()
        await support.grant_credits(self.sessions, "i1", limit=0, version=2)
        model, prompts = writer([function_draft()])
        self.assertEqual(await self.produce(draft, model), "stopped")
        saved = await self.row(draft)
        self.assertEqual((saved.status, saved.error, prompts), ("FAILED", "FEATURE_NOT_ENTITLED", []))

    async def test_a_second_run_of_a_finished_draft_does_nothing(self):
        draft = await self.create()
        model, prompts = writer([function_draft(), function_draft()])
        await self.produce(draft, model)
        self.assertEqual(await self.produce(draft, model), "skipped")
        self.assertEqual(len(prompts), 1)

    async def test_create_refuses_what_cannot_be_drafted(self):
        for kwargs, status, code in [
            ({"runtime": "postgres-16"}, 400, "VALIDATION_FAILED"),
            ({"course": "other"}, 404, "RESOURCE_NOT_FOUND"),
        ]:
            with self.subTest(kwargs=kwargs), self.assertRaises(ProblemDetailException) as raised:
                await self.create(**kwargs)
            self.assertEqual((raised.exception.status, raised.exception.code), (status, code))
        self.assertEqual(await self.rows(LabDraft), [])

    async def test_create_refuses_a_spent_plan_and_a_switched_off_capability(self):
        await support.grant_credits(self.sessions, "i1", limit=100, version=2)
        async with self.sessions() as db:
            from app.billing.credits import CreditService

            await CreditService(db).reserve("i1", "r1", 100)
            await CreditService(db).settle("r1", 100)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.create()
        self.assertEqual((raised.exception.status, raised.exception.code), (429, "QUOTA_EXCEEDED"))
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled(LAB_DRAFT_CAPABILITY, False, "admin", None)
        with self.assertRaises(ProblemDetailException) as raised:
            await self.create()
        self.assertEqual((raised.exception.status, raised.exception.code), (403, "CAPABILITY_DISABLED"))

    async def test_a_switched_off_capability_stops_a_queued_draft(self):
        draft = await self.create()
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled(LAB_DRAFT_CAPABILITY, False, "admin", None)
        model, prompts = writer([function_draft()])
        self.assertEqual(await self.produce(draft, model), "stopped")
        self.assertEqual(((await self.row(draft)).error, prompts), ("CAPABILITY_DISABLED", []))

    async def test_only_the_owner_reads_a_draft(self):
        draft = await self.create()
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await LabDraftService(db, self.client).get(support.user("i2", INSTRUCTOR), draft.id)
            self.assertEqual(raised.exception.status, 404)
            self.assertEqual((await LabDraftService(db, self.client).get(self.owner, draft.id)).id, draft.id)

    def test_it_is_registered_as_an_instructor_capability_without_tools_or_actions(self):
        capability = registry.get(LAB_DRAFT_CAPABILITY)
        self.assertEqual(capability.persona, Persona.INSTRUCTOR)
        self.assertEqual((capability.placements, capability.action_types, capability.writes), (frozenset(), frozenset(), False))


class LabDraftApiTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        await support.grant_credits(self.sessions, "i1", limit=100)
        self.who = support.user("i1", INSTRUCTOR)
        self.started: list[str] = []
        learning = FakeLearning()
        self.patches = [
            unittest.mock.patch.object(lab_api, "service_client", ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(learning))),
            unittest.mock.patch.object(lab_api, "start_lab_draft", self.start),
        ]
        for patch in self.patches:
            patch.start()
            self.addCleanup(patch.stop)
        app = FastAPI()
        app.include_router(lab_api.router)
        app.add_exception_handler(ProblemDetailException, problem_detail_exception_handler)
        app.add_exception_handler(RequestValidationError, validation_exception_handler)

        async def db():
            async with self.sessions() as session:
                yield session

        app.dependency_overrides[get_db] = db
        app.dependency_overrides[current_user] = lambda: self.who
        self.http = httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")
        self.addAsyncCleanup(self.http.aclose)

    async def start(self, draft_id: str) -> None:
        self.started.append(draft_id)

    BODY = {"courseId": "c1", "lessonId": "l1", "prompt": "Two sum", "runtimeId": "python-3.12"}

    async def test_post_queues_a_draft_and_get_returns_it(self):
        response = await self.http.post("/api/v1/assistant/lab-drafts", json=self.BODY)
        self.assertEqual(response.status_code, 202)
        body = response.json()
        self.assertEqual((body["status"], body["mode"], body["runtimeId"], body["cases"], body["signature"]),
                         ("QUEUED", "FUNCTION", "python-3.12", [], None))
        self.assertEqual(self.started, [body["id"]])
        got = await self.http.get(f"/api/v1/assistant/lab-drafts/{body['id']}")
        self.assertEqual((got.status_code, got.json()["status"]), (200, "QUEUED"))
        self.assertEqual((await self.http.get("/api/v1/assistant/lab-drafts/nope")).status_code, 404)

    async def test_a_non_instructor_is_refused(self):
        self.who = support.user("i1", support.LEARNER_PERMISSIONS)
        response = await self.http.post("/api/v1/assistant/lab-drafts", json=self.BODY)
        self.assertEqual((response.status_code, response.json()["code"]), (403, "FORBIDDEN"))
        self.assertEqual((await self.http.get("/api/v1/assistant/lab-drafts/x")).status_code, 403)
        self.assertEqual(self.started, [])

    async def test_a_bad_runtime_or_mode_is_a_validation_error(self):
        for change in ({"runtimeId": "ruby-3"}, {"mode": "PROJECT"}, {"prompt": ""}):
            response = await self.http.post("/api/v1/assistant/lab-drafts", json={**self.BODY, **change})
            self.assertEqual(response.status_code, 400)
        response = await self.http.post("/api/v1/assistant/lab-drafts", json={**self.BODY, "runtimeId": "postgres-16"})
        self.assertEqual(response.status_code, 400)


class ValidationTest(unittest.TestCase):
    def test_literals_follow_the_web_rules(self):
        good = [("int", "9"), ("int", " -3 "), ("int", "2.0"), ("long", "3000000000"), ("double", "2"), ("bool", "true"),
                ("string", '""'), ("char", '"a"'), ("int[]", "[]"), ("string[][]", '[["a"],[]]'),
                ("ListNode", "[1,2]"), ("TreeNode", "[]"), ("TreeNode", "[3,null,2]")]
        bad = [("int", "1.5"), ("int", "4294967296"), ("int", "true"), ("double", "NaN"), ("double", "true"),
               ("bool", "1"), ("string", "abc"), ("char", '"ab"'), ("int[]", "[1,null]"), ("int[][]", "[1]"),
               ("TreeNode", "[null,1]"), ("ListNode", "[1,null]"), ("int", ""), ("int[]", "[1,")]
        for kind, text in good:
            self.assertIsNone(literal_error(text, kind), (kind, text))
        for kind, text in bad:
            self.assertIsNotNone(literal_error(text, kind), (kind, text))

    def check(self, runtime: str = "python-3.12", **changes) -> list[str]:
        from app.lab_drafts.validation import check_draft

        return check_draft(DraftOutput.model_validate(function_draft(**changes)), "FUNCTION", runtime)[1]

    def test_identifiers_and_types_are_checked(self):
        bad = {**SIGNATURE, "functionName": "two sum", "returnType": "float",
               "params": [{"name": "class", "type": "int[]"}, {"name": "class", "type": "Matrix"}]}
        problems = " | ".join(self.check(signature=bad))
        for text in ("function name 'two sum'", "'class' is a reserved word", "unknown type 'Matrix'",
                     "unknown return type 'float'", "must be unique"):
            self.assertIn(text, problems)

    def test_the_function_must_be_in_the_runtime_shape(self):
        self.assertIn("class Solution", " ".join(self.check(solutionCode="def twoSum(nums, target):\n    pass")))
        self.assertIn("not valid Python", " ".join(self.check(solutionCode="class Solution:\n  def (:")))
        js = "var twoSum = function(nums, target) {\n    return [0, 1];\n};"
        self.assertEqual(self.check("node-22-js", solutionCode=js), [])
        self.assertTrue(self.check("java-21", solutionCode=js))

    def test_case_and_hint_counts(self):
        self.assertIn("propose 6 to 10 cases", " ".join(self.check(cases=function_cases(5))))
        self.assertIn("2 to 3", " ".join(self.check(hints=["one"])))
        self.assertIn("2 to 3", " ".join(self.check(hints=["a", "b", "c", "d"])))


class CatalogTest(unittest.TestCase):
    def test_it_matches_the_runtime_catalog_in_contracts(self):
        if not CONTRACT.exists():
            self.skipTest("contracts/ is not next to the service")
        spec = yaml.safe_load(CONTRACT.read_text(encoding="utf-8"))
        types = spec["valueTypes"]
        self.assertEqual(VALUE_TYPES, frozenset([*types["scalars"], *types["arrays"], *types["structures"]]))
        self.assertEqual(list(RUNTIMES), [r["id"] for r in spec["runtimes"]])
        for runtime in spec["runtimes"]:
            self.assertEqual(RUNTIMES[runtime["id"]].function_capable, runtime["stub"] is not None, runtime["id"])


if __name__ == "__main__":
    unittest.main()
