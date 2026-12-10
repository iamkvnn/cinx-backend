import assert from "node:assert/strict";
import { test } from "node:test";
import { DockerodeClient } from "../src/docker.ts";
import { gradeAttempt } from "../src/grade.ts";
import type { LabBundle, LabRunRequested } from "../src/types.ts";
import { catalog, programBundle, testConfig } from "./fixtures.ts";
import { ALL_TYPES, FUNCTION_RUNTIMES, helloBundle, identitySource, MAX_DEPTH, maxDepthBundle, PROGRAM_HELLO, ROW_SUMS, rowSumsBundle, SAMPLES } from "./samples.ts";

/** Real Docker, opt-in: `RUNNER_DOCKER_TESTS=1 pnpm test:docker`, after `images/build.sh`. */
const skip = process.env.RUNNER_DOCKER_TESTS ? false : "set RUNNER_DOCKER_TESTS=1 to run the tests that need Docker and the runner images";
const docker = DockerodeClient.fromSocket(process.env.DOCKER_SOCKET_PATH ?? "/var/run/docker.sock");
const deps = { docker, runtimes: catalog.runtimes, config: { ...testConfig, attemptTimeoutMs: 120_000 } };
const RUNTIMES = [...catalog.runtimes.keys()];
const T = { skip, timeout: 300_000 };

const job = (runtimeId: string, source: string, bundle: LabBundle, over: Partial<LabRunRequested> = {}): LabRunRequested => ({
  attemptId: `docker-test-${runtimeId}`,
  lessonId: "les",
  releaseId: "rel",
  contentHash: "h",
  purpose: "SUBMIT",
  runtimeId,
  source,
  caseIds: bundle.cases.map((c) => c.id),
  limits: { timeLimitMs: runtimeId === "postgres-16" ? 20_000 : 10_000, memoryLimitMb: 512, outputLimitBytes: 4096 },
  ...over,
});

const statuses = (r: { cases: { status: string }[] }) => r.cases.map((c) => c.status);

for (const id of RUNTIMES) {
  test(`${id}: a PROGRAM "hello" lab is graded PASSED`, T, async () => {
    const bundle = helloBundle(id);
    const result = await gradeAttempt(job(id, PROGRAM_HELLO[id], bundle), bundle, deps);
    assert.equal(result.outcome, "OK", JSON.stringify(result));
    assert.deepEqual(statuses(result), ["PASSED"], JSON.stringify(result));
    assert.ok(result.cases[0].timeMs >= 0);
  });
}

for (const id of FUNCTION_RUNTIMES) {
  test(`${id}: a FUNCTION lab with an int[][] parameter is graded PASSED, a wrong function WRONG_ANSWER`, T, async () => {
    const good = await gradeAttempt(job(id, ROW_SUMS[id], rowSumsBundle), rowSumsBundle, deps);
    assert.equal(good.outcome, "OK", JSON.stringify(good));
    assert.deepEqual(statuses(good), ["PASSED", "PASSED"], JSON.stringify(good));
    assert.equal(good.cases[0].stdout?.trim(), "[3,7]");
  });

  test(`${id}: a FUNCTION lab with a TreeNode parameter is graded PASSED`, T, async () => {
    const result = await gradeAttempt(job(id, MAX_DEPTH[id], maxDepthBundle), maxDepthBundle, deps);
    assert.equal(result.outcome, "OK", JSON.stringify(result));
    assert.deepEqual(statuses(result), ["PASSED", "PASSED", "PASSED"], JSON.stringify(result));
  });

  test(`${id}: every value type round-trips through the generated driver`, T, async () => {
    for (const type of ALL_TYPES) {
      const [input, expected] = SAMPLES[type];
      const bundle: LabBundle = {
        ...programBundle,
        mode: "FUNCTION",
        comparator: "VALUE",
        signature: { functionName: "f", params: [{ name: "x", type }], returnType: type },
        cases: [{ id: "c1", input, expected, visible: true, weight: 1 }],
      };
      const result = await gradeAttempt(job(id, identitySource(id, type), bundle), bundle, deps);
      assert.equal(result.outcome, "OK", `${id} ${type}: ${JSON.stringify(result)}`);
      assert.deepEqual(statuses(result), ["PASSED"], `${id} ${type}: ${JSON.stringify(result)}`);
    }
  });
}

test("a wrong function in each language is WRONG_ANSWER, not an error", T, async () => {
  const wrong: Record<string, string> = {
    "python-3.12": ROW_SUMS["python-3.12"].replace("sum(r)", "len(r)"),
    "node-22-js": ROW_SUMS["node-22-js"].replace("(a, b) => a + b, 0", "(a) => a + 1, 0"),
    "java-21": ROW_SUMS["java-21"].replace("r[i] += x", "r[i] += 1"),
    "cpp-gcc14": ROW_SUMS["cpp-gcc14"].replace("s += x", "s += 1"),
  };
  for (const [id, source] of Object.entries(wrong)) {
    const result = await gradeAttempt(job(id, source, rowSumsBundle), rowSumsBundle, deps);
    assert.deepEqual(statuses(result), ["WRONG_ANSWER", "WRONG_ANSWER"], `${id}: ${JSON.stringify(result)}`);
  }
});

test("python: the sandbox enforces the limits and isolation, and the container is removed", T, async () => {
  const bundle: LabBundle = { ...programBundle, comparator: "EXACT", cases: ["a", "b", "c", "d", "e", "f"].map((id) => ({ id, input: id + "\n", expected: "ok\n", visible: true, weight: 1 })) };
  const source = `
import sys, os, socket
c = sys.stdin.readline().strip()
if c == "a":
    while True: pass
elif c == "b":
    sys.stdout.write("x" * 100000)
elif c == "c":
    data = bytearray(900 * 1024 * 1024)
    data[::4096] = b"1" * len(data[::4096])
    print("ok")
elif c == "d":
    raise ValueError("boom")
elif c == "e":
    problems = []
    try:
        socket.create_connection(("1.1.1.1", 53), timeout=2); problems.append("network")
    except OSError: pass
    try:
        open("/etc/pwned", "w"); problems.append("rootfs")
    except OSError: pass
    open("/work/ok", "w").write("fine")
    if os.getuid() == 0: problems.append("root")
    print("ok" if not problems else "BAD " + ",".join(problems))
else:
    print("ok")
`;
  const before = (await docker.sweepStale(Number.MAX_SAFE_INTEGER)) + 0;
  const result = await gradeAttempt(job("python-3.12", source, bundle, { limits: { timeLimitMs: 1500, memoryLimitMb: 256, outputLimitBytes: 4096 } }), bundle, deps);
  assert.deepEqual(statuses(result), ["TIME_LIMIT", "OUTPUT_LIMIT", "MEMORY_LIMIT", "RUNTIME_ERROR", "PASSED", "PASSED"], JSON.stringify(result));
  assert.match(result.cases[3].stderr!, /ValueError: boom/);
  assert.equal(result.cases[1].stdout!.length, 4096);
  assert.ok(result.cases[0].timeMs >= 1400 && result.cases[0].timeMs < 4000, `time limit measured ${result.cases[0].timeMs}`);
  assert.equal(await docker.sweepStale(0), 0, `the attempt's container was removed (${before} stale ones were swept before)`);
});

test("java and c++: a compile error is COMPILE_ERROR with the compiler's message, once", T, async () => {
  for (const [id, source, hint] of [
    ["java-21", "public class Main { public static void main(String[] a) { int x = ; } }", /Main\.java:1/],
    ["cpp-gcc14", "int main() { return x; }", /error/],
    ["node-22-ts", "const x: number = 'a';\nconsole.log(x);", /solution\.ts\(1,/],
  ] as const) {
    const bundle = helloBundle(id);
    const result = await gradeAttempt(job(id, source, bundle), bundle, deps);
    assert.equal(result.outcome, "COMPILE_ERROR", id);
    assert.match(result.compileOutput!, hint, id);
    assert.deepEqual(result.cases, []);
  }
});

test("postgres: a fresh database per attempt, the setup script, a read-only learner and a statement timeout", T, async () => {
  const id = "postgres-16";
  const bundle: LabBundle = {
    ...programBundle,
    comparator: "EXACT",
    sqlSetup: "create table book(id int primary key, title text, price numeric); insert into book values (1,'Dune',9.5),(2,'Emma',null);",
    cases: [{ id: "c1", input: "", expected: "id\ttitle\tprice\n1\tDune\t9.5\n2\tEmma\tNULL\n", visible: true, weight: 1 }],
  };
  const ok = await gradeAttempt(job(id, "select * from book order by id", bundle), bundle, deps);
  assert.deepEqual(statuses(ok), ["PASSED"], JSON.stringify(ok));

  for (const evil of ["delete from book", "commit; drop table book", "create table x(a int)", "select pg_read_file('/etc/passwd')", "\\! id"]) {
    const result = await gradeAttempt(job(id, evil, bundle), bundle, deps);
    assert.notEqual(result.cases[0].status, "PASSED", evil);
    assert.equal(result.cases[0].status, "RUNTIME_ERROR", `${evil}: ${JSON.stringify(result)}`);
  }

  const slow = await gradeAttempt(job(id, "select pg_sleep(30)", bundle, { limits: { timeLimitMs: 1500, memoryLimitMb: 512, outputLimitBytes: 4096 } }), bundle, deps);
  assert.ok(["TIME_LIMIT", "RUNTIME_ERROR"].includes(slow.cases[0].status), JSON.stringify(slow));

  const again = await gradeAttempt(job(id, "select count(*) from book", bundle), bundle, deps);
  assert.equal(again.cases[0].stdout, "count\n2\n", "an earlier attempt's changes are gone: every attempt starts fresh");
});
