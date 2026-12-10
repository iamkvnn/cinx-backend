import assert from "node:assert/strict";
import { test } from "node:test";
import { processDelivery, resultHeaders, ResultPublisher, TOPOLOGY, type DeliveryIo } from "../src/amqp.ts";
import { internalError } from "../src/grade.ts";
import type { LabRunCompleted } from "../src/types.ts";
import { baseJob, contractValidators } from "./fixtures.ts";

const validators = contractValidators();
const body = (over: Record<string, unknown> = {}) => Buffer.from(JSON.stringify({ ...baseJob, ...over }));
const okResult: LabRunCompleted = {
  attemptId: "att-1", outcome: "OK", compileOutput: null,
  cases: [{ caseId: "c1", status: "PASSED", timeMs: 12, memoryKb: 900, stdout: "hi\n", stderr: null }],
  startedAt: "2026-11-15T00:00:00.000Z", finishedAt: "2026-11-15T00:00:01.000Z",
};

function harness(overrides: Partial<Parameters<typeof processDelivery>[2]> = {}) {
  const events: string[] = [];
  const io: DeliveryIo = { ack: () => events.push("ack"), nack: (requeue) => events.push(`nack:${requeue}`) };
  const deps = {
    run: async () => { events.push("graded"); return okResult; },
    publish: async () => { events.push("published"); },
    log: () => {},
    sleep: async () => {},
    ...overrides,
  };
  return { events, io, deps };
}

test("the delivery is acked only after the result is published and confirmed", async () => {
  let confirm!: () => void;
  const confirmed = new Promise<void>((r) => (confirm = r));
  const { events, io, deps } = harness({ publish: async () => { events.push("publish sent"); await confirmed; events.push("confirmed"); } });
  const done = processDelivery(body(), io, deps);
  await new Promise((r) => setImmediate(r));
  assert.deepEqual(events, ["graded", "publish sent"], "no ack while the confirm is pending");
  confirm();
  assert.equal(await done, "acked");
  assert.deepEqual(events, ["graded", "publish sent", "confirmed", "ack"]);
});

test("a malformed message is nacked without requeue and nothing is graded or published", async () => {
  for (const bad of [Buffer.from("not json"), Buffer.from("[]"), body({ purpose: "NOPE" }), body({ caseIds: "c1" }), body({ extra: 1 }), body({ limits: { timeLimitMs: 1, memoryLimitMb: 256, outputLimitBytes: 4096 } }), body({ attemptId: "" })]) {
    const { events, io, deps } = harness();
    assert.equal(await processDelivery(bad, io, deps), "rejected");
    assert.deepEqual(events, ["nack:false"]);
  }
});

test("a failed publish is retried, and the delivery is acked once the retry is confirmed", async () => {
  let calls = 0;
  const { events, io, deps } = harness({ publish: async () => { if (++calls < 3) throw new Error("nack from broker"); events.push("published"); } });
  assert.equal(await processDelivery(body(), io, deps), "acked");
  assert.equal(calls, 3);
  assert.deepEqual(events, ["graded", "published", "ack"]);
});

test("when the broker never confirms, the delivery goes back to the queue unacked", async () => {
  const { events, io, deps } = harness({ publish: async () => { throw new Error("channel closed"); } });
  assert.equal(await processDelivery(body(), io, deps), "requeued");
  assert.deepEqual(events, ["graded", "nack:true"]);
});

test("a grader that throws still produces an INTERNAL_ERROR result that is published and acked", async () => {
  const published: LabRunCompleted[] = [];
  const { events, io, deps } = harness({ run: async () => { throw new Error("docker is gone"); }, publish: async (r) => { published.push(r); } });
  assert.equal(await processDelivery(body(), io, deps), "acked");
  assert.equal(published[0].outcome, "INTERNAL_ERROR");
  assert.deepEqual(published[0].cases, []);
  assert.deepEqual(events, ["ack"]);
});

test("INTERNAL_ERROR results fit the contract", () => {
  assert.ok(validators.completed(internalError("a", "2026-11-15T00:00:00.000Z", "2026-11-15T00:00:01.000Z")), JSON.stringify(validators.completed.errors));
});

/** A confirm channel that records the publish and confirms (or nacks, or returns) it on demand. */
function fakeChannel(mode: "confirm" | "nack" | "return") {
  const published: { exchange: string; key: string; content: Buffer; options: Record<string, any> }[] = [];
  let onReturn: ((m: unknown) => void) | undefined;
  const channel = {
    on: (event: string, cb: (m: unknown) => void) => { if (event === "return") onReturn = cb; },
    publish: (exchange: string, key: string, content: Buffer, options: Record<string, any>, cb: (err: unknown) => void) => {
      published.push({ exchange, key, content, options });
      if (mode === "return") onReturn?.({ properties: { messageId: options.messageId } });
      setImmediate(() => cb(mode === "nack" ? new Error("nacked") : null));
      return true;
    },
  };
  return { channel: channel as never, published };
}

test("the result is published persistent, as JSON, with the standard headers, to the contract's exchange and key", async () => {
  const { channel, published } = fakeChannel("confirm");
  const publisher = new ResultPublisher(channel, () => new Date("2026-11-15T01:02:03.000Z"));
  await publisher.publish(okResult);
  const [p] = published;
  assert.equal(p.exchange, "cinx.domain.events");
  assert.equal(p.key, "runner.lab.run.completed");
  assert.equal(p.options.persistent, true);
  assert.equal(p.options.contentType, "application/json");
  assert.equal(p.options.messageId, p.options.headers.eventId);
  assert.match(p.options.headers.eventId, /^[0-9a-f-]{36}$/);
  assert.deepEqual({ ...p.options.headers, eventId: "x" }, { eventId: "x", eventType: "LabRunCompleted", eventVersion: 1, aggregateType: "LabAttempt", aggregateId: "att-1", occurredAt: "2026-11-15T01:02:03.000Z" });
  assert.ok(validators.headers(p.options.headers), JSON.stringify(validators.headers.errors));
  const payload = JSON.parse(p.content.toString());
  assert.ok(validators.completed(payload), JSON.stringify(validators.completed.errors));
  assert.deepEqual(payload, okResult, "the payload is the result and nothing else");
});

test("a nacked or unroutable publish rejects, so the delivery is not acked", async () => {
  await assert.rejects(new ResultPublisher(fakeChannel("nack").channel).publish(okResult), /nacked/);
  await assert.rejects(new ResultPublisher(fakeChannel("return").channel).publish(okResult), /unroutable/);
});

test("the topology is the contract's", () => {
  assert.deepEqual(TOPOLOGY, {
    requestExchange: "learning.events.exchange", requestKey: "learning.lab.run.requested", queue: "runner.lab-run.queue",
    deadLetterExchange: "dlx.exchange", deadLetterKey: "runner.lab-run.dlq", deadLetterQueue: "runner.lab-run.dlq",
    resultExchange: "cinx.domain.events", resultKey: "runner.lab.run.completed",
  });
  assert.equal(resultHeaders(okResult, "e", "t").aggregateId, "att-1");
});

test("the contract's own request schema accepts a job the runner accepts", () => {
  assert.ok(validators.requested(JSON.parse(body().toString())), JSON.stringify(validators.requested.errors));
});
