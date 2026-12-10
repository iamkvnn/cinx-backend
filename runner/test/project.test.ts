import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { gradeProject, lastBytes, refusePath } from "../src/project.ts";
import { runJob } from "../src/job.ts";
import type { ExecRequest, ExecResult } from "../src/sandbox.ts";
import type { FileRole, LabRunRequested, ProjectBundle } from "../src/types.ts";
import { baseJob, catalog, contractValidators, FakeDocker, testConfig } from "./fixtures.ts";
import { projectJob, projectOf, stacks } from "./stack-fixtures.ts";
import { readTar } from "./tar-reader.ts";

const here = dirname(fileURLToPath(import.meta.url));
const report = (name: string) => readFileSync(resolve(here, "reports", name), "utf8");
const validators = contractValidators();

interface Script {
  run?: Partial<ExecResult>;
  /** What reading the report back returns; null for no report. */
  documents?: string | null;
  log?: string;
}

/** A fake Docker that answers the four kinds of exec a project makes: tar, the layout script, the test run, the report and the log. */
function projectDocker(script: Script = {}) {
  return new FakeDocker((req: ExecRequest) => {
    const text = req.cmd[2] ?? "";
    if (req.cmd[0] === "tar") return undefined;
    if (text.startsWith("set -e")) return undefined;
    if (text.startsWith("echo 1000")) return script.run;
    if (req.cmd[0] === "tail") return { stdout: script.log ?? "" };
    if (req.user === "0" && text.includes("-L")) return { stdout: script.documents ?? "" };
    return undefined;
  });
}

const deps = (docker: FakeDocker) => ({ docker, stacks, config: testConfig });
const runExec = (docker: FakeDocker) => docker.execs.find((e) => e.cmd[2]?.startsWith("echo 1000"))!;
const ownTar = (docker: FakeDocker) => readTar(docker.execs.find((e) => e.cmd[0] === "tar")!.stdinBytes!);
const rootTar = (docker: FakeDocker) => readTar(docker.execs.find((e) => e.user === "0" && e.cmd[2]?.startsWith("set -e"))!.stdinBytes!);

const python = projectOf("python-pytest", "solution");
const pytestXml = report("pytest.xml");

test("the attempt's files are written as the sandbox user, and nothing else is in that archive", async () => {
  const docker = projectDocker({ documents: pytestXml });
  await gradeProject(projectJob("python-pytest", { ...python.files, "notes/mine.txt": "hi" }), python.bundle, deps(docker));
  const entries = ownTar(docker);
  assert.deepEqual(entries.filter((e) => !e.dir).map((e) => e.path).sort(), ["notes/mine.txt", "solution/stack.py"]);
  assert.ok(entries.every((e) => e.uid === 10001 && e.gid === 10001));
  assert.equal(docker.execs.find((e) => e.cmd[0] === "tar")!.user, undefined, "no --user: the container's own user, 10001");
  assert.equal(entries.find((e) => e.path === "solution/stack.py")!.content, python.files["solution/stack.py"]);
});

test("the fixed files are written as root, read-only (444 files, 555 directories), after the learner's", async () => {
  const docker = projectDocker({ documents: pytestXml });
  await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker));
  const order = docker.execs.map((e) => (e.cmd[0] === "tar" ? "learner" : e.user === "0" && e.cmd[2]?.startsWith("set -e") ? "root" : ""));
  assert.ok(order.indexOf("learner") < order.indexOf("root"));
  const entries = rootTar(docker);
  const files = entries.filter((e) => !e.dir);
  assert.deepEqual(files.map((e) => e.path).sort(), ["conftest.py", "pytest.ini", "tests/test_stack.py"]);
  assert.ok(files.every((e) => e.mode === 0o444 && e.uid === 0 && e.gid === 0));
  assert.deepEqual(entries.filter((e) => e.dir).map((e) => [e.path, e.mode, e.uid]), [["tests", 0o555, 0]]);
  const layout = docker.execs.find((e) => e.user === "0" && e.cmd[2]?.startsWith("set -e"))!.cmd[2];
  assert.match(layout, /mkdir -m 0733 \/work\/\.cinx-report/, "the report directory is writable and not listable");
  assert.match(layout, /chown 0:0 \/work && chmod 0555 \/work/, "the work dir itself is root-owned and read-only");
  assert.match(layout, /\/opt\/stack\/overlay/);
});

test("the stack's own files come from the catalog, never from the bundle or the attempt", async () => {
  const forged: ProjectBundle = { ...python.bundle, files: python.bundle.files.map((f) => (f.path === "pytest.ini" ? { ...f, content: "[pytest]\naddopts = --forged\n" } : f)) };
  const docker = projectDocker({ documents: pytestXml });
  await gradeProject(projectJob("python-pytest", python.files), forged, deps(docker));
  const ini = rootTar(docker).find((e) => e.path === "pytest.ini")!;
  assert.equal(ini.content, stacks.get("python-pytest")!.files.find((f) => f.path === "pytest.ini")!.content);
});

const hiddenPath = "tests/hidden/test_stack_extra.py";
const withHidden = projectOf("python-pytest", "solution", [{ path: hiddenPath, role: "HIDDEN_TEST" as FileRole, content: "def test_secret():\n    assert True\n" }]);

test("a run never writes hidden tests; a submit and the checks write them", async () => {
  for (const [purpose, written] of [["RUN", false], ["SUBMIT", true], ["VALIDATE_SOLUTION", true], ["VALIDATE_STARTER", true]] as const) {
    const docker = projectDocker({ documents: pytestXml });
    await gradeProject(projectJob("python-pytest", withHidden.files, { purpose }), withHidden.bundle, deps(docker));
    const paths = rootTar(docker).map((e) => e.path);
    assert.equal(paths.includes(hiddenPath), written, purpose);
    assert.ok(paths.includes("tests/test_stack.py"), `${purpose} keeps the visible test`);
  }
  const run = projectDocker({ documents: pytestXml });
  await gradeProject(projectJob("python-pytest", withHidden.files, { purpose: "RUN" }), withHidden.bundle, deps(run));
  assert.ok(!JSON.stringify(run.execs.map((e) => [e.cmd, e.stdinBytes?.toString("latin1")])).includes("test_secret"), "no exec of a run carries the hidden test's content");
});

test("a path that is absolute, climbs out, or names a lab file or a stack file is refused: BUILD_ERROR, no container", async () => {
  const bad = ["/etc/passwd", "../x.py", "a/../../x.py", "a//b.py", "./x.py", "a\\b.py", "node_modules/x.js", ".cinx-report/x", "tests/test_stack.py", "pytest.ini", "conftest.py", hiddenPath, "tests", "tests/test_stack.py/x", "x\n.py", ""];
  for (const path of bad) {
    const docker = projectDocker();
    const result = await gradeProject(projectJob("python-pytest", { ...python.files, [path]: "x" }), withHidden.bundle, deps(docker));
    assert.equal(result.outcome, "BUILD_ERROR", JSON.stringify(path));
    assert.match(result.buildLog!, /^Refused: /);
    assert.deepEqual(result.tests, []);
    assert.equal(docker.specs.length, 0, `${JSON.stringify(path)} never reached a container`);
  }
  assert.equal(refusePath("pkg/mod.py", new Set(["tests/a.py"])), null);
  assert.equal(refusePath("tests/mine.py", new Set(["tests/a.py"])), null, "a new file beside a fixed one is fine");
  assert.equal(refusePath(`${"d/".repeat(130)}x.py`, new Set()) === null, false, "a path ustar cannot hold is refused");
});

test("a refused hidden path on a RUN is refused too, since the lab owns it whether or not a run writes it", async () => {
  const result = await gradeProject(projectJob("python-pytest", { ...python.files, [hiddenPath]: "x" }, { purpose: "RUN" }), withHidden.bundle, deps(projectDocker()));
  assert.equal(result.outcome, "BUILD_ERROR");
});

test("the container is the stack's image with the job's memory, a 512 MB work dir and no network; it is removed afterwards", async () => {
  const docker = projectDocker({ documents: pytestXml });
  await gradeProject(projectJob("python-pytest", python.files, { limits: { timeLimitMs: 30_000, memoryLimitMb: 1536, outputLimitBytes: 4096 } }), python.bundle, deps(docker));
  assert.equal(docker.specs.length, 1);
  const spec = docker.specs[0];
  assert.equal(spec.image, "cinx-runner/stack-python:1");
  assert.equal(spec.memoryMb, 1536);
  assert.equal(spec.workSizeMb, 512);
  assert.equal(spec.pidsLimit, 256);
  assert.deepEqual(spec.capAdd, ["CHOWN", "DAC_OVERRIDE", "FOWNER"]);
  assert.equal(spec.user, "10001:10001");
  assert.equal(docker.removed, 1);
});

test("the test command runs as the sandbox user under the run's whole time limit, with a random report path in the 0733 directory", async () => {
  const paths: string[] = [];
  for (let i = 0; i < 2; i++) {
    const docker = projectDocker({ documents: pytestXml });
    await gradeProject(projectJob("python-pytest", python.files, { limits: { timeLimitMs: 45_000, memoryLimitMb: 512, outputLimitBytes: 4096 } }), python.bundle, deps(docker));
    const run = runExec(docker);
    assert.equal(run.user, undefined);
    assert.equal(run.timeoutMs, 45_000);
    const m = /--junit-xml=(\/work\/\.cinx-report\/[0-9a-f]{32}\.xml)/.exec(run.cmd[2]);
    assert.ok(m, run.cmd[2]);
    assert.match(run.cmd[2], /exec python -m pytest -q -p no:cacheprovider .*>\/tmp\/\.cinx-run\.log 2>&1$/);
    paths.push(m[1]);
    const read = docker.execs.find((e) => e.user === "0" && e.cmd[2]?.includes("-L"))!;
    assert.equal(read.cmd[4], m[1], "the report is read back from the path the test was given");
  }
  assert.notEqual(paths[0], paths[1], "a new random path for every attempt");
});

test("a reportDir stack gets a directory path, and every TEST-*.xml in it is read", async () => {
  const java = projectOf("java-maven", "solution");
  const docker = projectDocker({ documents: `${report("surefire-CalcTest.xml")}\n<!--CINX-FILE-->\n` });
  const result = await gradeProject(projectJob("java-maven", java.files), java.bundle, deps(docker));
  assert.match(runExec(docker).cmd[2], /-DreportsDirectory=\/work\/\.cinx-report\/[0-9a-f]{32} test/);
  assert.ok(docker.execs.some((e) => e.user === "0" && e.cmd[2]?.includes("TEST-*.xml")));
  assert.equal(result.outcome, "OK");
  assert.equal(result.tests!.length, 7);
});

function assertContract(result: unknown) {
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
}

test("a report with tests is OK whatever the exit code, and the payload matches the contract", async () => {
  const docker = projectDocker({ run: { exitCode: 1 }, documents: pytestXml, log: "collected 7 items" });
  const result = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker));
  assert.equal(result.outcome, "OK");
  assert.equal(result.tests!.length, 7);
  assert.equal(result.buildLog, "collected 7 items");
  assert.deepEqual(result.cases, []);
  assert.equal(result.compileOutput, null);
  assertContract(result);
});

test("no report, or a report with no test, is BUILD_ERROR with the log; no test list", async () => {
  for (const documents of [null, "<testsuites/>", "not xml at all"]) {
    const docker = projectDocker({ run: { exitCode: 2 }, documents, log: "SyntaxError: invalid syntax" });
    const result = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker));
    assert.equal(result.outcome, "BUILD_ERROR", String(documents));
    assert.deepEqual(result.tests, []);
    assert.equal(result.buildLog, "SyntaxError: invalid syntax");
    assertContract(result);
  }
  const silent = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(projectDocker({ run: { exitCode: 2 } })));
  assert.match(silent.buildLog!, /No test report was produced \(exit code 2\)/);
});

test("a collection failure is BUILD_ERROR even though a report exists", async () => {
  const docker = projectDocker({ documents: report("pytest-collect.xml"), log: "ImportError" });
  const result = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker));
  assert.equal(result.outcome, "BUILD_ERROR");
  assert.deepEqual(result.tests, []);
});

test("a run that passes its time limit is TIME_LIMIT with whatever reported, and says so in the log", async () => {
  const docker = projectDocker({ run: { timedOut: true, exitCode: null }, documents: report("surefire-CalcTest.xml"), log: "running" });
  const java = projectOf("java-maven", "solution");
  const result = await gradeProject(projectJob("java-maven", java.files), java.bundle, deps(docker));
  assert.equal(result.outcome, "TIME_LIMIT");
  assert.equal(result.tests!.length, 7);
  assert.match(result.buildLog!, /^running\nTime limit exceeded\.$/);
  assertContract(result);
  const none = await gradeProject(projectJob("java-maven", java.files), java.bundle, deps(projectDocker({ run: { timedOut: true, exitCode: null } })));
  assert.equal(none.outcome, "TIME_LIMIT");
  assert.deepEqual(none.tests, []);
});

test("the build log is the last 16 KB, cut on a character boundary, and never names the report path", async () => {
  const log = `${"é".repeat(20_000)}\nend`;
  const docker = projectDocker({ documents: pytestXml, log });
  const result = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker));
  assert.ok(Buffer.byteLength(result.buildLog!) <= 16384);
  assert.ok(result.buildLog!.endsWith("\nend"));
  assert.ok(!result.buildLog!.includes("�"));
  assert.equal(lastBytes("short", 100), "short");

  const spy = projectDocker({ documents: pytestXml });
  const original = spy.handler;
  spy.handler = (req) => (req.cmd[0] === "tail" ? { stdout: `JUNIT report written to ${/--junit-xml=(\S+)/.exec(runExec(spy).cmd[2])![1]}` } : original(req));
  const scrubbed = await gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(spy));
  assert.match(scrubbed.buildLog!, /^JUNIT report written to \/work\/\.cinx-report\/<report>\.xml$/);
});

test("a failure of Docker is thrown, not turned into a result, and the container is still removed", async () => {
  const docker = projectDocker({ documents: pytestXml });
  const original = docker.handler;
  docker.handler = (req) => (req.cmd[0] === "tar" ? { exitCode: 2, stderr: "tar: broken" } : original(req));
  await assert.rejects(gradeProject(projectJob("python-pytest", python.files), python.bundle, deps(docker)), /could not write the attempt's files: tar: broken/);
  assert.equal(docker.removed, 1);
  await assert.rejects(gradeProject(projectJob("nope", {}), python.bundle, deps(projectDocker())), /unknown stack nope/);
  await assert.rejects(gradeProject(projectJob("java-maven", {}), python.bundle, deps(projectDocker())), /bundle is for stack python-pytest/);
});

test("runJob sends a PROJECT job to the project grader and a CODE job to the code grader, and a mismatch is INTERNAL_ERROR", async () => {
  const docker = projectDocker({ documents: pytestXml });
  const project = await runJob(projectJob("python-pytest", python.files), { docker, runtimes: catalog.runtimes, stacks, config: testConfig, bundle: async () => python.bundle });
  assert.equal(project.outcome, "OK");
  assert.equal(project.tests!.length, 7);

  const mismatch = await runJob(baseJob as LabRunRequested, { docker, runtimes: catalog.runtimes, stacks, config: testConfig, bundle: async () => python.bundle });
  assert.equal(mismatch.outcome, "INTERNAL_ERROR");
  const wrongWay = await runJob(projectJob("python-pytest", python.files), { docker, runtimes: catalog.runtimes, stacks, config: testConfig, bundle: async () => ({ ...(await import("./fixtures.ts")).programBundle }) });
  assert.equal(wrongWay.outcome, "INTERNAL_ERROR");
  const noStacks = await runJob(projectJob("python-pytest", python.files), { docker, runtimes: catalog.runtimes, config: testConfig, bundle: async () => python.bundle });
  assert.equal(noStacks.outcome, "INTERNAL_ERROR");
});

test("each framework's `file` is the project-relative path of the test source, as in the bundle, and testId is <path>::<name path>", async () => {
  const cases: [string, string, string, string][] = [
    // stack, report text with its names mapped onto the template's test, expected VISIBLE_TEST path
    ["python-pytest", report("pytest.xml").replaceAll("tests.test_mix", "tests.test_stack"), "tests/test_stack.py", "tests/test_stack.py::test_ok"],
    ["web-static", report("vitest.xml").replaceAll("tests/mix.test.js", "tests/main.test.js"), "tests/main.test.js", "tests/main.test.js::group > inner > deep test"],
    ["java-maven", report("surefire-CalcTest.xml").replaceAll("lab.CalcTest", "lab.CalculatorTest"), "src/test/java/lab/CalculatorTest.java", "src/test/java/lab/CalculatorTest.java::Inner > nested"],
  ];
  for (const [stack, xml, path, sampleId] of cases) {
    const project = projectOf(stack, "solution");
    const visible = project.bundle.files.filter((f) => f.role === "VISIBLE_TEST").map((f) => f.path);
    assert.ok(visible.includes(path), `${stack} template has ${path}`);
    const docker = projectDocker({ documents: xml });
    const result = await gradeProject(projectJob(stack, project.files), project.bundle, deps(docker));
    const tests = result.tests!.filter((t) => t.file === path);
    assert.ok(tests.length >= 5, `${stack}: ${JSON.stringify(result.tests!.map((t) => t.file))}`);
    assert.ok(result.tests!.every((t) => t.testId.startsWith(`${t.file}::`)), stack);
    assert.ok(result.tests!.some((t) => t.testId === sampleId), `${stack}: ${JSON.stringify(result.tests!.map((t) => t.testId))}`);
    assert.ok(result.tests!.every((t) => visible.includes(t.file) || t.file === "tests/broken.test.js"), stack);
  }
});
