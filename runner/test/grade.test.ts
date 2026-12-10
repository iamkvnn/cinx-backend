import assert from "node:assert/strict";
import { test } from "node:test";
import { gradeAttempt } from "../src/grade.ts";
import { runJob } from "../src/job.ts";
import type { ExecRequest } from "../src/sandbox.ts";
import type { LabBundle, LabRunRequested } from "../src/types.ts";
import { baseJob, catalog, contractValidators, FakeDocker, functionBundle, programBundle, testConfig } from "./fixtures.ts";

const deps = (docker: FakeDocker) => ({ docker, runtimes: catalog.runtimes, config: testConfig });
const stdinOf = (req: ExecRequest) => req.stdin;
const validators = contractValidators();

function assertContract(result: unknown) {
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
}

test("each case is graded against its expected output and the payload matches the contract", async () => {
  const docker = new FakeDocker((req) => (req.stdin === "world\n" ? { stdout: "WORLD\n" } : req.stdin === "hello\n" ? { stdout: "hello\n" } : undefined));
  const result = await gradeAttempt(baseJob, programBundle, deps(docker));
  assert.equal(result.outcome, "OK");
  assert.deepEqual(result.cases.map((c) => [c.caseId, c.status]), [["c1", "PASSED"], ["c2", "WRONG_ANSWER"]]);
  assert.equal(result.cases[0].memoryKb, 2048);
  assert.deepEqual(Object.keys(result).sort(), ["attemptId", "cases", "compileOutput", "finishedAt", "outcome", "startedAt"]);
  assertContract(result);
});

test("the container gets the limits the job asks for, one container per attempt, and is removed afterwards", async () => {
  const docker = new FakeDocker((req) => ({ stdout: req.stdin }));
  await gradeAttempt({ ...baseJob, limits: { timeLimitMs: 1500, memoryLimitMb: 512, outputLimitBytes: 2048 } }, programBundle, deps(docker));
  assert.equal(docker.specs.length, 1);
  const spec = docker.specs[0];
  assert.equal(spec.image, "cinx-runner/python:3.12");
  assert.equal(spec.memoryMb, 512);
  assert.equal(spec.labels["cinx.runner"], "1");
  const runs = docker.runs();
  assert.equal(runs.length, 2);
  assert.ok(runs.every((r) => r.timeoutMs === 1500 && r.stdoutLimit === 2048));
  assert.match(runs[0].cmd[2], /exec python3 -I solution\.py$/);
  assert.equal(docker.removed, 1);
});

test("a case that runs out of time is TIME_LIMIT, whatever it printed", async () => {
  const docker = new FakeDocker((req) => (req.stdin === "hello\n" ? { timedOut: true, exitCode: null, stdout: "hello\n", elapsedMs: 3000 } : { stdout: "world\n" }));
  const result = await gradeAttempt(baseJob, programBundle, deps(docker));
  assert.deepEqual(result.cases.map((c) => c.status), ["TIME_LIMIT", "PASSED"]);
  assert.equal(result.cases[0].timeMs, 3000);
});

test("output past the limit is cut and reported as OUTPUT_LIMIT", async () => {
  const docker = new FakeDocker((req) => (req.stdin === "hello\n" ? { stdoutExceeded: true, exitCode: 137, stdout: "x".repeat(4096) } : { stdout: "world\n" }));
  const result = await gradeAttempt(baseJob, programBundle, deps(docker));
  assert.equal(result.cases[0].status, "OUTPUT_LIMIT");
  assert.equal(result.cases[0].stdout!.length, 4096);
  assertContract(result);
});

test("a crash is RUNTIME_ERROR with its stderr, and an out-of-memory kill is MEMORY_LIMIT", async () => {
  const docker = new FakeDocker((req) =>
    req.stdin === "hello\n" ? { exitCode: 1, stderr: "Traceback...\nValueError" } : { exitCode: 137, stderr: "" },
  );
  const result = await gradeAttempt(baseJob, programBundle, deps(docker));
  assert.deepEqual(result.cases.map((c) => c.status), ["RUNTIME_ERROR", "MEMORY_LIMIT"]);
  assert.match(result.cases[0].stderr!, /ValueError/);
  assert.equal(result.cases[1].stderr, null);
});

test("stdout and stderr stay within the contract's sizes", async () => {
  const docker = new FakeDocker(() => ({ stdout: "é".repeat(40000), stderr: "e".repeat(10000), exitCode: 1 }));
  const result = await gradeAttempt({ ...baseJob, limits: { ...baseJob.limits, outputLimitBytes: 65536 } }, programBundle, deps(docker));
  assert.ok(Buffer.byteLength(result.cases[0].stdout!) <= 65536);
  assert.ok(Buffer.byteLength(result.cases[0].stderr!) <= 4096);
  assertContract(result);
});

test("a compile error stops the attempt: COMPILE_ERROR, 8 KB at most, no cases, nothing run", async () => {
  const docker = new FakeDocker((req) => (req.cmd[2]?.includes("javac") ? { exitCode: 1, stderr: "Main.java:3: error: ';' expected\n" + "x".repeat(20000) } : undefined));
  const result = await gradeAttempt({ ...baseJob, runtimeId: "java-21", source: "class Main {" }, programBundle, deps(docker));
  assert.equal(result.outcome, "COMPILE_ERROR");
  assert.deepEqual(result.cases, []);
  assert.match(result.compileOutput!, /';' expected/);
  assert.ok(Buffer.byteLength(result.compileOutput!) <= 8192);
  assert.equal(docker.runs().length, 0);
  assert.equal(docker.removed, 1);
  assertContract(result);
});

test("the program is compiled once per attempt, not once per case", async () => {
  const docker = new FakeDocker((req) => ({ stdout: req.stdin }));
  await gradeAttempt({ ...baseJob, runtimeId: "cpp-gcc14" }, programBundle, deps(docker));
  assert.equal(docker.execs.filter((e) => e.cmd[2]?.includes("g++")).length, 1);
  assert.equal(docker.runs().length, 2);
});

test("a compile that times out is a COMPILE_ERROR", async () => {
  const docker = new FakeDocker((req) => (req.cmd[2]?.includes("g++") ? { timedOut: true, exitCode: null } : undefined));
  const result = await gradeAttempt({ ...baseJob, runtimeId: "cpp-gcc14" }, programBundle, deps(docker));
  assert.equal(result.outcome, "COMPILE_ERROR");
});

test("EXPECTED collects each case's stdout and compares nothing", async () => {
  const docker = new FakeDocker((req) => ({ stdout: `out:${req.stdin?.trim()}\n` }));
  const bundle: LabBundle = { ...programBundle, cases: programBundle.cases.map((c) => ({ ...c, expected: null })) };
  const result = await gradeAttempt({ ...baseJob, purpose: "EXPECTED" }, bundle, deps(docker));
  assert.deepEqual(result.cases.map((c) => [c.status, c.stdout]), [["PASSED", "out:hello\n"], ["PASSED", "out:world\n"]]);
});

test("EXPECTED still reports a crash or a timeout", async () => {
  const docker = new FakeDocker(() => ({ exitCode: 1, stderr: "boom" }));
  const bundle: LabBundle = { ...programBundle, cases: programBundle.cases.map((c) => ({ ...c, expected: null })) };
  const result = await gradeAttempt({ ...baseJob, purpose: "EXPECTED" }, bundle, deps(docker));
  assert.equal(result.cases[0].status, "RUNTIME_ERROR");
});

test("a graded run with a missing expected output is the runner's error, not a wrong answer", async () => {
  const docker = new FakeDocker((req) => ({ stdout: req.stdin }));
  const bundle: LabBundle = { ...programBundle, cases: programBundle.cases.map((c) => ({ ...c, expected: null })) };
  await assert.rejects(gradeAttempt(baseJob, bundle, deps(docker)), /no expected output/);
});

test("RUN on a custom input runs once, returns customOutput and no cases", async () => {
  const docker = new FakeDocker((req) => ({ stdout: `got ${req.stdin}` }));
  const result = await gradeAttempt({ ...baseJob, purpose: "RUN", customInput: "abc", caseIds: [] }, programBundle, deps(docker));
  assert.equal(result.customOutput, "got abc");
  assert.deepEqual(result.cases, []);
  assert.equal(docker.runs().length, 1);
  assertContract(result);
});

test("a custom run that fails shows the error in customOutput", async () => {
  const docker = new FakeDocker(() => ({ exitCode: 1, stderr: "NameError: x" }));
  const result = await gradeAttempt({ ...baseJob, purpose: "RUN", customInput: "abc", caseIds: [] }, programBundle, deps(docker));
  assert.equal(result.outcome, "OK");
  assert.match(result.customOutput!, /NameError/);
});

test("RUN without a custom input runs the listed (visible) cases only", async () => {
  const docker = new FakeDocker((req) => ({ stdout: req.stdin }));
  const result = await gradeAttempt({ ...baseJob, purpose: "RUN", caseIds: ["c1"] }, programBundle, deps(docker));
  assert.deepEqual(result.cases.map((c) => c.caseId), ["c1"]);
});

test("FUNCTION mode runs the generated driver and compares values, not text", async () => {
  const docker = new FakeDocker((req) => (req.stdin?.startsWith("[[1,2]") ? { stdout: "[3, 7]\n" } : { stdout: "[6]\n" }));
  const result = await gradeAttempt({ ...baseJob, source: "class Solution:\n    def rowSums(self, grid): return []\n" }, functionBundle, deps(docker));
  assert.deepEqual(result.cases.map((c) => c.status), ["PASSED", "WRONG_ANSWER"]);
  const written = docker.execs.find((e) => e.cmd.includes("/work/solution.py"))!;
  assert.ok(written.stdin!.includes("class Solution:") && written.stdin!.includes("_cvt"));
  assert.equal(stdinOf(docker.runs()[0]), "[[1,2],[3,4]]\n");
});

test("FUNCTION mode maps compile-error line numbers back past the prelude", async () => {
  const docker = new FakeDocker((req) => (req.cmd[2]?.includes("tsc") ? { exitCode: 2, stdout: "solution.ts(17,3): error TS2322: bad" } : undefined));
  const result = await gradeAttempt({ ...baseJob, runtimeId: "node-22-ts", source: "function rowSums(grid: number[][]): number[] { return 1; }" }, functionBundle, deps(docker));
  assert.equal(result.outcome, "COMPILE_ERROR");
  assert.match(result.compileOutput!, /solution\.ts\(\d+,3\)/);
  assert.doesNotMatch(result.compileOutput!, /solution\.ts\(17,/);
});

test("the attempt's total time is a hard cap: later cases are TIME_LIMIT and nothing more runs", async () => {
  const docker = new FakeDocker((req) => ({ stdout: req.stdin }));
  let t = 0;
  const clock = () => (t += 40_000);
  const cfg = { ...testConfig, attemptTimeoutMs: 50_000 };
  const { Sandbox } = await import("../src/sandbox.ts");
  const sandbox = await Sandbox.open(docker, catalog.runtimes.get("python-3.12")!, { memoryLimitMb: 64, attemptId: "a", config: cfg, now: clock });
  const first = await sandbox.run(["true"], { timeoutMs: 100_000, stdoutLimit: 10 });
  assert.equal(first.attemptExpired, false);
  assert.equal(docker.execs[0].timeoutMs, 10_000);
  const second = await sandbox.run(["true"], { timeoutMs: 1000, stdoutLimit: 10 });
  assert.equal(second.attemptExpired, true);
  assert.equal(second.timedOut, true);
  assert.equal(docker.execs.length, 1);
});

test("a Docker failure becomes an INTERNAL_ERROR result with no cases", async () => {
  const docker = new FakeDocker();
  docker.createError = new Error("No such image: cinx-runner/python:3.12");
  const logs: string[] = [];
  const result = await runJob(baseJob, { ...deps(docker), bundle: async () => programBundle, log: (m) => logs.push(m) });
  assert.equal(result.outcome, "INTERNAL_ERROR");
  assert.deepEqual(result.cases, []);
  assert.equal(result.compileOutput, null);
  assertContract(result);
  assert.match(logs[0], /No such image/);
});

test("a bundle that cannot be fetched becomes an INTERNAL_ERROR result", async () => {
  const result = await runJob(baseJob, { ...deps(new FakeDocker()), bundle: async () => { throw new Error("learning is down"); } });
  assert.equal(result.outcome, "INTERNAL_ERROR");
});

test("an unknown runtime is an INTERNAL_ERROR", async () => {
  const job: LabRunRequested = { ...baseJob, runtimeId: "ruby-3" };
  const result = await runJob(job, { ...deps(new FakeDocker()), bundle: async () => programBundle });
  assert.equal(result.outcome, "INTERNAL_ERROR");
});

test("PostgreSQL: setup, lockdown and the query run in one container; rows are compared as text", async () => {
  const docker = new FakeDocker((req) => {
    const cmd = req.cmd.join(" ");
    if (cmd.includes("-U learner")) return { stdout: "id\tname\n1\tada\n" };
    return undefined;
  });
  const bundle: LabBundle = {
    ...programBundle,
    comparator: "EXACT",
    sqlSetup: "create table t(id int, name text);",
    cases: [{ id: "c1", input: "", expected: "id\tname\n1\tada\n", visible: true, weight: 1 }],
  };
  const result = await gradeAttempt({ ...baseJob, runtimeId: "postgres-16", source: "select * from t order by id", caseIds: ["c1"] }, bundle, deps(docker));
  assert.equal(result.cases[0].status, "PASSED");
  assert.equal(docker.specs.length, 1);
  const setup = docker.execs.find((e) => e.stdin === "create table t(id int, name text);");
  assert.ok(setup, "the setup script reaches psql on stdin");
  assert.ok(docker.execs.some((e) => e.cmd.join(" ").includes("default_transaction_read_only")));
  const query = docker.execs.find((e) => e.cmd.includes("-U") && e.cmd.includes("learner"))!;
  assert.ok(query.cmd.includes("select * from t order by id"));
  assert.equal(query.timeoutMs, 3000);
});

test("PostgreSQL: a psql meta-command is refused, a SQL error is RUNTIME_ERROR, a bad setup is COMPILE_ERROR", async () => {
  const bundle: LabBundle = { ...programBundle, comparator: "EXACT", cases: [{ id: "c1", input: "", expected: "x", visible: true, weight: 1 }] };
  const job = { ...baseJob, runtimeId: "postgres-16", caseIds: ["c1"] };
  const refused = await gradeAttempt({ ...job, source: "\\! ls" }, bundle, deps(new FakeDocker()));
  assert.equal(refused.cases[0].status, "RUNTIME_ERROR");
  assert.match(refused.cases[0].stderr!, /meta-commands/);

  const failing = new FakeDocker((req) => (req.cmd.includes("learner") && req.cmd.includes("-c") && req.cmd.includes("-A") ? { exitCode: 1, stderr: 'ERROR:  relation "t" does not exist' } : undefined));
  const sqlError = await gradeAttempt({ ...job, source: "select * from t" }, bundle, deps(failing));
  assert.equal(sqlError.cases[0].status, "RUNTIME_ERROR");

  const badSetup = new FakeDocker((req) => (req.stdin === "boom;" ? { exitCode: 3, stderr: "syntax error at boom" } : undefined));
  const out = await gradeAttempt({ ...job, source: "select 1" }, { ...bundle, sqlSetup: "boom;" }, deps(badSetup));
  assert.equal(out.outcome, "COMPILE_ERROR");
  assert.match(out.compileOutput!, /SQL setup failed/);
});
