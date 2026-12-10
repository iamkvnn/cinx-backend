import assert from "node:assert/strict";
import { test } from "node:test";
import { CODE_QUEUE, declareQueue, PROJECT_QUEUE, TOPOLOGY, type DeclareChannel } from "../src/amqp.ts";
import { MalformedMessage, parseJob } from "../src/job.ts";
import { baseJob, contractValidators } from "./fixtures.ts";
import { projectJob } from "./stack-fixtures.ts";

const validators = contractValidators();
const body = (job: object) => Buffer.from(JSON.stringify(job));

function recorder() {
  const calls: unknown[][] = [];
  const channel: DeclareChannel = {
    assertExchange: async (...a) => void calls.push(["exchange", ...a]),
    assertQueue: async (...a) => void calls.push(["queue", ...a]),
    bindQueue: async (...a) => void calls.push(["bind", ...a]),
  };
  return { calls, channel };
}

test("the project queue is the contract's: its own key and queue on learning's exchange, its own dead-letter queue on dlx", async () => {
  assert.deepEqual(PROJECT_QUEUE, { queue: "runner.lab-project.queue", key: "learning.lab.project-run.requested", deadLetterKey: "runner.lab-project.dlq", deadLetterQueue: "runner.lab-project.dlq" });
  const { calls, channel } = recorder();
  await declareQueue(channel, PROJECT_QUEUE);
  assert.deepEqual(calls, [
    ["exchange", "learning.events.exchange", "topic", { durable: true }],
    ["exchange", "dlx.exchange", "direct", { durable: true }],
    ["queue", "runner.lab-project.dlq", { durable: true }],
    ["bind", "runner.lab-project.dlq", "dlx.exchange", "runner.lab-project.dlq"],
    ["queue", "runner.lab-project.queue", { durable: true, arguments: { "x-dead-letter-exchange": "dlx.exchange", "x-dead-letter-routing-key": "runner.lab-project.dlq" } }],
    ["bind", "runner.lab-project.queue", "learning.events.exchange", "learning.lab.project-run.requested"],
  ]);
});

test("the CODE queue is declared exactly as before", async () => {
  const { calls, channel } = recorder();
  await declareQueue(channel, CODE_QUEUE);
  assert.deepEqual(calls.at(-2), ["queue", TOPOLOGY.queue, { durable: true, arguments: { "x-dead-letter-exchange": TOPOLOGY.deadLetterExchange, "x-dead-letter-routing-key": TOPOLOGY.deadLetterKey } }]);
  assert.deepEqual(calls.at(-1), ["bind", "runner.lab-run.queue", "learning.events.exchange", "learning.lab.run.requested"]);
});

test("a PROJECT job the contract's schema accepts is accepted, with its files", () => {
  const job = projectJob("python-pytest", { "a.py": "x = 1" });
  assert.ok(validators.requested(job), JSON.stringify(validators.requested.errors));
  const parsed = parseJob(body(job));
  assert.equal(parsed.kind, "PROJECT");
  assert.deepEqual(parsed.files, { "a.py": "x = 1" });
  assert.equal(parseJob(body({ ...job, limits: { timeLimitMs: 300_000, memoryLimitMb: 2048, outputLimitBytes: 4096 } })).limits.timeLimitMs, 300_000);
});

test("a CODE job keeps its old limits, and files belong to PROJECT only", () => {
  assert.throws(() => parseJob(body({ ...baseJob, limits: { timeLimitMs: 300_000, memoryLimitMb: 256, outputLimitBytes: 4096 } })), /timeLimitMs/);
  assert.throws(() => parseJob(body({ ...baseJob, files: {} })), /files belong to a PROJECT job/);
  assert.equal(parseJob(body({ ...baseJob, kind: "CODE" })).kind, "CODE");
});

test("a malformed PROJECT job is rejected for the dead-letter queue", () => {
  const ok = projectJob("python-pytest", {});
  const bad: Record<string, object> = {
    "kind of the future": { ...ok, kind: "QUIZ" },
    "no files": { ...ok, files: undefined },
    "files as a list": { ...ok, files: ["a"] },
    "a number as content": { ...ok, files: { "a.py": 1 } },
    "121 files": { ...ok, files: Object.fromEntries(Array.from({ length: 121 }, (_, i) => [`f${i}.py`, ""])) },
    "a file over 256 KB": { ...ok, files: { "a.py": "x".repeat(262145) } },
    "files over 3 MB": { ...ok, files: Object.fromEntries(Array.from({ length: 13 }, (_, i) => [`f${i}.py`, "x".repeat(250_000)])) },
    "time over 300 s": { ...ok, limits: { timeLimitMs: 300_001, memoryLimitMb: 512, outputLimitBytes: 4096 } },
  };
  for (const [name, job] of Object.entries(bad)) assert.throws(() => parseJob(body(job)), MalformedMessage, name);
});

test("a PROJECT delivery is graded and its result, tests included, matches the contract", async () => {
  const { processDelivery } = await import("../src/amqp.ts");
  const published: unknown[] = [];
  const result = {
    attemptId: "project-test-python-pytest", outcome: "OK" as const, compileOutput: null, cases: [],
    tests: [{ testId: "tests/t.py::a", file: "tests/t.py", name: "a", status: "FAILED" as const, timeMs: 3, message: "assert 1 == 2" }],
    buildLog: "1 failed", startedAt: "2026-11-15T00:00:00.000Z", finishedAt: "2026-11-15T00:00:01.000Z",
  };
  const events: string[] = [];
  const outcome = await processDelivery(body(projectJob("python-pytest", { "a.py": "" })), { ack: () => events.push("ack"), nack: () => events.push("nack") }, {
    run: async (job) => (job.kind === "PROJECT" ? result : (undefined as never)),
    publish: async (r) => void published.push(r),
    log: () => {},
  });
  assert.equal(outcome, "acked");
  assert.deepEqual(published, [result]);
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
});
