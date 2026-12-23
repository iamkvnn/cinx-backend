import json
import unittest
from pathlib import Path

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support  # noqa: F401

import yaml
from pydantic_ai.messages import ModelResponse, TextPart, UserPromptPart
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.usage import RequestUsage, RunUsage

from app.lab_drafts import catalog
from app.lab_drafts.catalog import RUNTIMES, VALUE_TYPES
from app.lab_drafts.service import _keep_recipe, build_prompt, write_draft
from app.lab_drafts.validation import (DraftOutput, EnvironmentOutput, ProjectOutput, check_environment, check_project,
                                       literal_error)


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


LABS = Path(__file__).resolve().parents[2] / "contracts" / "labs"
EDITABLE = "def add(a, b):\n    # BEGIN SOLUTION\n    return a + b\n    # END SOLUTION\n"
TEST = "from solution.add import add\n\ndef test_add():\n    assert add(1, 2) == 3\n"


def project_files(*extra: dict) -> list[dict]:
    return [{"path": "solution/add.py", "role": "EDITABLE", "content": EDITABLE},
            {"path": "tests/test_add.py", "role": "VISIBLE_TEST", "content": TEST},
            {"path": "tests/hidden/test_add_hidden.py", "role": "HIDDEN_TEST", "content": TEST}, *extra]


def project_draft(**changes) -> dict:
    return {"statement": STATEMENT, "files": project_files(), "hints": ["Đọc đề.", "Cộng."], "estimatedMinutes": 30,
            **changes}


def step(**changes) -> dict:
    return {"title": "Tạo tệp", "body": "Tạo tệp a.txt", "checkScript": "test -f a.txt", "solveScript": "touch a.txt",
            "hints": ["touch"], **changes}


def environment_draft(recipe: dict | None = None, **changes) -> dict:
    return {"statement": STATEMENT, "estimatedMinutes": 30, "steps": [step()],
            "recipe": {"packages": ["jq", "jq"], "services": [{"id": "nginx", "learnerEditable": True}],
                       "files": [{"path": "data/in.json", "content": "{}", "executable": False}],
                       "learnerScript": "mkdir -p out", "app": None, **(recipe or {})}, **changes}



class WriteDraftTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_rejected_proposal_is_retried_once_with_its_problems(self):
        model, prompts = writer([function_draft(cases=function_cases(1)), function_draft()])
        payload, problems = await write_draft("Two sum", "FUNCTION", "python-3.12", model, RunUsage())
        self.assertEqual([], problems)
        self.assertEqual(SIGNATURE["functionName"], payload["signature"]["functionName"])
        self.assertIn("rejected", prompts[1])

    async def test_two_bad_proposals_give_none_and_the_problems(self):
        model, _ = writer([project_draft(files=[]), project_draft(files=[])])
        payload, problems = await write_draft("Add", None, None, model, RunUsage(), kind="PROJECT",
                                              stack_id="python-fastapi")
        self.assertIsNone(payload)
        self.assertTrue(problems)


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

    def test_an_sql_lab_has_a_shown_and_a_hidden_case_without_input(self):
        from app.lab_drafts.validation import check_draft

        code = "WITH t(n) AS (VALUES (1))\n-- BEGIN SOLUTION\nSELECT n FROM t\n-- END SOLUTION\n"
        for cases in ([], function_cases(7)):
            draft = DraftOutput.model_validate(function_draft(signature=None, solutionCode=code, cases=cases))
            payload, problems = check_draft(draft, "PROGRAM", "postgres-16")
            self.assertEqual(problems, [])
            self.assertEqual(payload["cases"], [{"name": "Test 1", "input": "", "visible": True},
                                                {"name": "Test 2", "input": "", "visible": False}])
        prompt = build_prompt("count orders", "PROGRAM", "postgres-16")
        self.assertIn("no stdin", prompt)
        self.assertNotIn("6 to 10 cases", prompt)

    def test_case_and_hint_counts(self):
        self.assertIn("propose 6 to 10 cases", " ".join(self.check(cases=function_cases(5))))
        self.assertIn("2 to 3", " ".join(self.check(hints=["one"])))
        self.assertIn("2 to 3", " ".join(self.check(hints=["...", "…"])))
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


class ProjectRulesTest(unittest.TestCase):
    def problems(self, **changes) -> str:
        return " | ".join(check_project(ProjectOutput.model_validate(project_draft(**changes)), "python-pytest")[1])

    def test_a_good_project_has_no_problem(self):
        self.assertEqual(self.problems(), "")

    def test_stack_files_are_not_overwritten(self):
        ini = {"path": "pytest.ini", "role": "READ_ONLY", "content": "[pytest]\naddopts = -x\n"}
        self.assertIn("belongs to the stack", self.problems(files=project_files(ini)))
        echoed = {**ini, "content": catalog.STACKS["python-pytest"].stack_files["pytest.ini"]}
        payload, problems = check_project(
            ProjectOutput.model_validate(project_draft(files=project_files(echoed))), "python-pytest")
        self.assertEqual(problems, [])
        self.assertNotIn("pytest.ini", [f["path"] for f in payload["files"]])

    def test_learnings_limits_and_completeness(self):
        for change, text in [
            ({"path": "../x.py", "role": "READ_ONLY", "content": ""}, ".. segments"),
            ({"path": "/x", "role": "READ_ONLY", "content": ""}, "relative path"),
            ({"path": "x", "role": "STACK", "content": ""}, "role must be"),
            ({"path": "big.txt", "role": "READ_ONLY", "content": "a" * (256 * 1024 + 1)}, "larger than 256 KB"),
            ({"path": "solution", "role": "READ_ONLY", "content": ""}, "itself a file"),
            ({"path": "src/x.py", "role": "EDITABLE", "content": "x = 1"}, "BEGIN SOLUTION"),
            ({"path": "check.py", "role": "HIDDEN_TEST", "content": ""}, "does not run a test"),
        ]:
            with self.subTest(text=text):
                self.assertIn(text, self.problems(files=project_files(change)))
        self.assertIn("at least one HIDDEN_TEST", self.problems(files=project_files()[:2]))
        self.assertIn("estimatedMinutes", self.problems(estimatedMinutes=500))


class EnvironmentRulesTest(unittest.TestCase):
    def problems(self, recipe: dict | None = None, image: str = "ubuntu-base", **changes) -> str:
        out = EnvironmentOutput.model_validate(environment_draft(recipe, **changes))
        return " | ".join(check_environment(out, image)[1])

    def test_allow_lists_paths_scripts_and_limits(self):
        self.assertEqual(self.problems(), "")
        for recipe, text in [
            ({"services": [{"id": "docker"}]}, "not in the allowed list"),
            ({"services": [{"id": "postgresql"}]}, "not offered on the image"),
            ({"services": [{"id": "redis"}, {"id": "redis"}]}, "listed twice"),
            ({"files": [{"path": "/etc/passwd", "content": ""}]}, "relative path inside"),
            ({"files": [{"path": "a/../b", "content": ""}]}, "relative path inside"),
            ({"learnerScript": "sudo apt install x"}, "cannot use sudo"),
            ({"app": {"command": "a\nb"}}, "one line"),
        ]:
            with self.subTest(text=text):
                self.assertIn(text, self.problems(recipe))
        self.assertIn("1 to 20 steps", self.problems(steps=[]))
        self.assertIn("1 to 20 steps", self.problems(steps=[step()] * 21))
        self.assertIn("checkScript is empty", self.problems(steps=[step(checkScript="x" * 40000)]))


class TestFileReadTest(unittest.TestCase):
    def test_a_test_that_reads_through_url_is_sent_back(self):
        files = [{"path": "index.html", "role": "EDITABLE", "content": "<p></p>"},
                 {"path": "tests/a.test.js", "role": "VISIBLE_TEST",
                  "content": "readFileSync(new URL('../index.html', import.meta.url), 'utf8')"}]
        out = ProjectOutput.model_validate({"statement": "s" * 200, "files": files, "hints": ["a", "b"],
                                            "estimatedMinutes": 20})
        payload, problems = check_project(out, "web-static")
        self.assertIsNone(payload)
        self.assertTrue(any("new URL" in p for p in problems), problems)


class AppFolderTest(unittest.TestCase):
    def test_the_work_dir_is_written_as_empty_as_the_runner_expects(self):
        for given in (".", "./", ""):
            out = EnvironmentOutput.model_validate(environment_draft({"app": {"command": "node s.js", "dir": given}}))
            payload, problems = check_environment(out, "ubuntu-node")
            self.assertEqual(([], ""), (problems, payload["recipe"]["app"]["dir"]), given)
        out = EnvironmentOutput.model_validate(environment_draft({"app": {"command": "x", "dir": "a/./b"}}))
        self.assertIsNone(check_environment(out, "ubuntu-node")[0])


class CatalogCopyTest(unittest.TestCase):
    def load(self, name: str) -> dict:
        path = LABS / name
        if not path.exists():
            self.skipTest("contracts/ is not next to the service")
        return yaml.safe_load(path.read_text(encoding="utf-8"))

    def test_stacks_match_the_contract(self):
        spec = self.load("cinx-lab-stacks.yaml")
        self.assertEqual(list(catalog.STACKS), [s["id"] for s in spec["stacks"]])
        for item in spec["stacks"]:
            stack = catalog.STACKS[item["id"]]
            self.assertEqual((stack.label, stack.test_framework, list(stack.libraries)),
                             (item["label"], item["testFramework"], item["libraries"]))
            owned = {f["path"]: f["content"] for f in item["template"] if f["role"] == "STACK"}
            self.assertEqual(stack.stack_files, owned, item["id"])
            self.assertEqual(set(stack.stack_files), set(item["stackFiles"]))
            self.assertEqual(list(stack.layout),
                             [(f["path"], f["role"]) for f in item["template"] if f["role"] != "STACK"])
        limits = spec["limits"]
        self.assertEqual((catalog.MAX_PROJECT_FILES, catalog.MAX_FILE_BYTES, catalog.MAX_PROJECT_BYTES),
                         (limits["maxFiles"], limits["maxFileBytes"], limits["maxProjectBytes"]))

    def test_environments_match_the_contract(self):
        spec = self.load("cinx-lab-environments.yaml")
        recipe, scripts = spec["recipe"], spec["scripts"]
        self.assertEqual(list(catalog.PACKAGES), [p["name"] for p in recipe["packages"]])
        self.assertEqual(
            [(s.id, s.label, list(s.editable), list(s.ports), list(s.images)) for s in catalog.SERVICES.values()],
            [(s["id"], s["label"], s["editable"], s["ports"], s.get("images", [])) for s in recipe["services"]])
        self.assertEqual(catalog.IMAGES, {i["id"]: (i["label"], ", ".join(i["tools"])) for i in spec["images"]})
        self.assertEqual(
            (catalog.MAX_PACKAGES, catalog.MAX_RECIPE_FILES, catalog.MAX_RECIPE_FILE_BYTES,
             catalog.MAX_LEARNER_SCRIPT_BYTES, catalog.MAX_APP_COMMAND_CHARS, catalog.MAX_SCRIPT_BYTES,
             catalog.MAX_STEPS, catalog.WORK_DIR),
            (recipe["maxPackages"], recipe["maxFiles"], recipe["maxFileBytes"], recipe["maxLearnerScriptBytes"],
             recipe["app"]["maxCommandChars"], scripts["maxScriptBytes"], scripts["maxSteps"],
             spec["machine"]["workDir"]))


class FixKeepsTheMachineTest(unittest.TestCase):
    def test_parts_left_empty_come_from_the_draft_and_changed_ones_stay(self):
        payload = {"recipe": {"packages": [], "services": [], "files": [], "learnerScript": "echo new", "app": None}}
        _keep_recipe(payload, {"recipe": {"services": [{"id": "nginx"}], "files": [{"path": "server.js"}],
                                          "learnerScript": "echo old"}})
        self.assertEqual([{"id": "nginx"}], payload["recipe"]["services"])
        self.assertEqual([{"path": "server.js"}], payload["recipe"]["files"])
        self.assertEqual("echo new", payload["recipe"]["learnerScript"])


class UnmaskedDraftTest(unittest.TestCase):
    def test_addresses_in_the_draft_and_errors_reach_the_model(self):
        prompt = build_prompt("nginx tới 127.0.0.1:3000", None, None, kind="ENVIRONMENT", image_id="ubuntu-node",
                              fix={"draft": {"check": "curl http://127.0.0.1:3000"}, "errors": "502 từ 10.0.0.5"})
        self.assertIn("http://127.0.0.1:3000", prompt)
        self.assertIn("10.0.0.5", prompt)
        self.assertNotIn("[ip]", prompt)


if __name__ == "__main__":
    unittest.main()
