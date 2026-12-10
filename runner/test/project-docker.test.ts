import assert from "node:assert/strict";
import { test } from "node:test";
import { DockerodeClient } from "../src/docker.ts";
import { gradeProject } from "../src/project.ts";
import type { LabRunCompleted } from "../src/types.ts";
import { projectConfig, projectJob, projectOf, stacks } from "./stack-fixtures.ts";

/** Real Docker, opt-in: `RUNNER_DOCKER_TESTS=1 pnpm test:docker`, after `images/build.sh`. */
const skip = process.env.RUNNER_DOCKER_TESTS ? false : "set RUNNER_DOCKER_TESTS=1 to run the tests that need Docker and the runner images";
const docker = DockerodeClient.fromSocket(process.env.DOCKER_SOCKET_PATH ?? "/var/run/docker.sock");
const deps = { docker, stacks, config: projectConfig };
const T = { skip, timeout: 600_000 };

const brief = (r: LabRunCompleted) => JSON.stringify({ outcome: r.outcome, tests: r.tests, log: r.buildLog });

for (const id of stacks.keys()) {
  test(`${id}: the solution passes every test, the starter does not, and a file that overwrites a test is refused`, T, async () => {
    const solution = projectOf(id, "solution");
    const good = await gradeProject(projectJob(id, solution.files), solution.bundle, deps);
    assert.equal(good.outcome, "OK", brief(good));
    assert.ok(good.tests!.length >= 1, brief(good));
    assert.ok(good.tests!.every((t) => t.status === "PASSED"), brief(good));
    assert.ok(good.tests!.every((t) => t.testId.includes("::") && t.timeMs >= 0));

    const starter = projectOf(id, "starter");
    const bad = await gradeProject(projectJob(id, starter.files), starter.bundle, deps);
    const failed = bad.outcome === "BUILD_ERROR" || (bad.outcome === "OK" && bad.tests!.some((t) => t.status !== "PASSED"));
    assert.ok(failed, `the starter must fail: ${brief(bad)}`);

    const testPath = solution.bundle.files.find((f) => f.role === "VISIBLE_TEST")!.path;
    const tamper = await gradeProject(projectJob(id, { ...solution.files, [testPath]: "// always green" }), solution.bundle, deps);
    assert.equal(tamper.outcome, "BUILD_ERROR", brief(tamper));
    assert.match(tamper.buildLog!, /reserved/);
    assert.deepEqual(tamper.tests, []);
  });
}

const python = projectOf("python-pytest", "solution");
const PROBE = `import os


def blocked(action):
    try:
        action()
    except OSError:
        return True
    return False


def test_fixed_files_cannot_be_touched():
    assert os.getuid() == 10001
    assert blocked(lambda: open("tests/test_stack.py", "w"))
    assert blocked(lambda: os.remove("tests/test_stack.py"))
    assert blocked(lambda: os.rename("tests/test_stack.py", "tests/moved.py"))
    assert blocked(lambda: open("pytest.ini", "w"))
    assert blocked(lambda: os.remove("conftest.py"))
    assert blocked(lambda: open("another.py", "w"))
    assert blocked(lambda: os.mkdir("another"))
    assert blocked(lambda: open("tests/new_test_file.py", "w"))
    assert blocked(lambda: os.listdir("/work/.cinx-report"))
    assert blocked(lambda: open("/opt/stack/overlay/x", "w"))
    open("solution/stack.py", "a").close()
`;

test("python-pytest: code in the test process cannot edit a test, a stack file, the work dir or list the report directory", T, async () => {
  const result = await gradeProject(projectJob("python-pytest", { ...python.files, "tests/test_probe.py": PROBE }), python.bundle, deps);
  assert.equal(result.outcome, "OK", brief(result));
  const probe = result.tests!.find((t) => t.testId === "tests/test_probe.py::test_fixed_files_cannot_be_touched");
  assert.equal(probe?.status, "PASSED", brief(result));
});

test("python-pytest: a run does not put hidden tests in the sandbox, a submit does", T, async () => {
  const hidden = projectOf("python-pytest", "solution", [{ path: "tests/hidden/test_extra.py", role: "HIDDEN_TEST", content: "def test_secret():\n    assert True\n" }]);
  const spy = `import pathlib


def test_hidden_file_is_absent():
    assert not pathlib.Path("tests/hidden").exists()
    needle = "test_" + "secret"
    assert not any(needle in p.read_text() for p in pathlib.Path("/work").rglob("*.py"))
`;
  const files = { ...hidden.files, "tests/test_spy.py": spy };
  const run = await gradeProject(projectJob("python-pytest", files, { purpose: "RUN" }), hidden.bundle, deps);
  assert.equal(run.outcome, "OK", brief(run));
  assert.ok(!run.tests!.some((t) => t.name === "test_secret"), brief(run));
  assert.equal(run.tests!.find((t) => t.name === "test_hidden_file_is_absent")?.status, "PASSED", brief(run));
  assert.ok(!JSON.stringify(run).includes("test_secret"), "nothing a run returns names the hidden test");

  const submit = await gradeProject(projectJob("python-pytest", files, { purpose: "SUBMIT" }), hidden.bundle, deps);
  assert.ok(submit.tests!.some((t) => t.testId === "tests/hidden/test_extra.py::test_secret" && t.status === "PASSED"), brief(submit));
  assert.equal(submit.tests!.find((t) => t.name === "test_hidden_file_is_absent")?.status, "FAILED", "the submit's sandbox holds the hidden file");
});

test("python-pytest: a run past its time limit is TIME_LIMIT; a syntax error and a broken import are BUILD_ERROR", T, async () => {
  const slow = await gradeProject(projectJob("python-pytest", { ...python.files, "solution/stack.py": "while True:\n    pass\n" }, { limits: { timeLimitMs: 4000, memoryLimitMb: 512, outputLimitBytes: 4096 } }), python.bundle, deps);
  assert.equal(slow.outcome, "TIME_LIMIT", brief(slow));
  assert.match(slow.buildLog!, /Time limit exceeded/);

  for (const source of ["def broken(:\n", "from nothing_here import x\n"]) {
    const result = await gradeProject(projectJob("python-pytest", { ...python.files, "solution/stack.py": source }), python.bundle, deps);
    assert.equal(result.outcome, "BUILD_ERROR", brief(result));
    assert.deepEqual(result.tests, []);
    assert.ok(result.buildLog!.length > 0);
  }
});

test("web-static: a learner file that breaks the module is BUILD_ERROR (every test file fails to load)", T, async () => {
  const web = projectOf("web-static", "solution");
  const result = await gradeProject(projectJob("web-static", { ...web.files, "main.js": "import { x } from './nothing.js';\nexport const greet = () => x;\n" }), web.bundle, deps);
  assert.equal(result.outcome, "BUILD_ERROR", brief(result));
});

test("java-maven: a compile error is BUILD_ERROR with Maven's message", T, async () => {
  const java = projectOf("java-maven", "solution");
  const result = await gradeProject(projectJob("java-maven", { ...java.files, "src/main/java/lab/Calculator.java": "package lab;\npublic class Calculator { int add( }\n" }), java.bundle, deps);
  assert.equal(result.outcome, "BUILD_ERROR", brief(result));
  assert.match(result.buildLog!, /Calculator\.java/);
});
