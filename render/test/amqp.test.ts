import assert from "node:assert/strict";
import { test } from "node:test";
import { declareCancelQueue, declareQueue, parseCancel, processDelivery, ResultPublisher, TOPOLOGY, type DeliveryIo, type ProcessDeps } from "../src/amqp.ts";
import { runBuild } from "../src/build.ts";
import type { BuildResult } from "../src/types.ts";
import { contractValidators, fakeDeps, requestBody, scene, videoRequest } from "./fixtures.ts";

const validators = contractValidators();
const completed: BuildResult = {
  type: "completed",
  event: { buildId: "b-1", files: [{ role: "pdf", key: "k.pdf", contentType: "application/pdf", bytes: 10 }], rendererVersion: "unknown" },
};

function harness(overrides: Partial<ProcessDeps> = {}) {
  const events: string[] = [];
  const published: BuildResult[] = [];
  const io: DeliveryIo = { ack: () => events.push("ack"), nack: (requeue) => events.push(`nack:${requeue}`) };
  const deps: ProcessDeps = {
    run: async () => { events.push("built"); return completed; },
    publish: async (r) => { events.push("published"); published.push(r); },
    log: () => {},
    sleep: async () => {},
    ...overrides,
  };
  return { events, published, io, deps };
}

/** The real handler behind processDelivery, with a fake browser and bucket. */
function withBuild() {
  const { deps: buildDeps, uploads } = fakeDeps();
  return { uploads, run: (r: Parameters<typeof runBuild>[0]) => runBuild(r, buildDeps) };
}

test("the delivery is acked only after the result is published and confirmed", async () => {
  let confirm!: () => void;
  const confirmed = new Promise<void>((r) => (confirm = r));
  const { events, io, deps } = harness({ publish: async () => { events.push("publish sent"); await confirmed; events.push("confirmed"); } });
  const done = processDelivery(requestBody(), io, deps);
  await new Promise((r) => setImmediate(r));
  assert.deepEqual(events, ["built", "publish sent"], "no ack while the confirm is pending");
  confirm();
  assert.equal(await done, "acked");
  assert.deepEqual(events, ["built", "publish sent", "confirmed", "ack"]);
});

test("a request that breaks the contract is answered render.lesson.build.failed INVALID_REQUEST and acked, without running", async () => {
  const bad: Record<string, unknown>[] = [
    { kind: "AUDIO" },
    { scenes: Array.from({ length: 41 }, (_, i) => scene({ id: `s${i}` })) },
    { outputKeys: {} },
  ];
  for (const over of bad) {
    const { events, published, io, deps } = harness();
    assert.equal(await processDelivery(requestBody(over), io, deps), "acked");
    assert.deepEqual(events, ["published", "ack"]);
    assert.equal(published[0].type, "failed");
    assert.equal(published[0].event.buildId, "b-1");
    assert.equal(published[0].event.code, "INVALID_REQUEST");
    assert.ok(validators.failed(published[0].event), JSON.stringify(validators.failed.errors));
  }
});

test("a body with no build id is nacked without requeue and nothing is built or published", async () => {
  for (const unreadable of [Buffer.from("not json"), Buffer.from("[]"), requestBody({ buildId: "" })]) {
    const { events, io, deps } = harness();
    assert.equal(await processDelivery(unreadable, io, deps), "rejected");
    assert.deepEqual(events, ["nack:false"]);
  }
});

test("a failed publish is retried, and the delivery is acked once the retry is confirmed", async () => {
  let calls = 0;
  const { events, io, deps } = harness({ publish: async () => { if (++calls < 3) throw new Error("nack from broker"); events.push("published"); } });
  assert.equal(await processDelivery(requestBody(), io, deps), "acked");
  assert.equal(calls, 3);
  assert.deepEqual(events, ["built", "published", "ack"]);
});

test("when the broker never confirms, the delivery goes back to the queue unacked", async () => {
  const { events, io, deps } = harness({ publish: async () => { throw new Error("channel closed"); } });
  assert.equal(await processDelivery(requestBody(), io, deps), "requeued");
  assert.deepEqual(events, ["built", "nack:true"]);
});

test("a handler that throws still produces RENDER_FAILED that is published and acked", async () => {
  const { events, published, io, deps } = harness({ run: async () => { throw new Error("chrome crashed"); } });
  assert.equal(await processDelivery(requestBody(), io, deps), "acked");
  assert.deepEqual(published[0].event, { buildId: "b-1", code: "RENDER_FAILED", message: "The render worker could not complete the build." });
  assert.deepEqual(events, ["published", "ack"]);
});

test("a READING_PDF request goes through the real handler to a completed result", async () => {
  const { run, uploads } = withBuild();
  const { published, io, deps } = harness({ run });
  assert.equal(await processDelivery(requestBody(), io, deps), "acked");
  assert.equal(published[0].type, "completed");
  assert.deepEqual(uploads.map((u) => u.key), ["ai-builds/b-1/lesson.pdf"]);
  assert.ok(validators.completed(published[0].event), JSON.stringify(validators.completed.errors));
});

test("a VIDEO request goes through the real handler to a completed result the contract accepts", async () => {
  const { run, uploads } = withBuild();
  const { published, io, deps } = harness({ run });
  await processDelivery(Buffer.from(JSON.stringify(videoRequest())), io, deps);
  assert.equal(published[0].type, "completed");
  assert.deepEqual(uploads.map((u) => u.key).sort(), ["ai-builds/b-1/lesson.mp4", "ai-builds/b-1/lesson.vtt"]);
  assert.ok(validators.completed(published[0].event), JSON.stringify(validators.completed.errors));
});

test("a VIDEO request naming a voice outside the list is answered INVALID_REQUEST and nothing is uploaded", async () => {
  const { run, uploads } = withBuild();
  const { published, io, deps } = harness({ run });
  await processDelivery(Buffer.from(JSON.stringify(videoRequest({ voice: "my-own-clone" }))), io, deps);
  assert.equal(published[0].type, "failed");
  assert.equal((published[0].event as { code: string }).code, "INVALID_REQUEST");
  assert.deepEqual(uploads, []);
});

/** A confirm channel that records the publish and confirms (or nacks, or returns) it on demand. */
function fakeChannel(mode: "confirm" | "nack" | "return") {
  const sent: { exchange: string; key: string; content: Buffer; options: Record<string, any> }[] = [];
  let onReturn: ((m: unknown) => void) | undefined;
  const channel = {
    on: (event: string, cb: (m: unknown) => void) => { if (event === "return") onReturn = cb; },
    publish: (exchange: string, key: string, content: Buffer, options: Record<string, any>, cb: (err: unknown) => void) => {
      sent.push({ exchange, key, content, options });
      if (mode === "return") onReturn?.({ properties: { messageId: options.messageId } });
      setImmediate(() => cb(mode === "nack" ? new Error("nacked") : null));
      return true;
    },
  };
  return { channel: channel as never, sent };
}

test("results are published persistent, as JSON, with the standard headers, to the contract's exchange and keys", async () => {
  const { channel, sent } = fakeChannel("confirm");
  const publisher = new ResultPublisher(channel, () => new Date("2026-11-24T01:02:03.000Z"));
  await publisher.publish(completed);
  await publisher.publish({ type: "failed", event: { buildId: "b-2", code: "RENDER_FAILED", message: "boom" } });
  const [ok, ko] = sent;
  assert.deepEqual([ok.exchange, ok.key, ko.exchange, ko.key], ["cinx.domain.events", "render.lesson.build.completed", "cinx.domain.events", "render.lesson.build.failed"]);
  assert.equal(ok.options.persistent, true);
  assert.equal(ok.options.mandatory, true);
  assert.equal(ok.options.contentType, "application/json");
  assert.equal(ok.options.messageId, ok.options.headers.eventId);
  assert.deepEqual({ ...ok.options.headers, eventId: "x" }, { eventId: "x", eventType: "LessonBuildCompleted", eventVersion: 1, aggregateType: "LessonBuild", aggregateId: "b-1", occurredAt: "2026-11-24T01:02:03.000Z" });
  assert.equal(ko.options.headers.eventType, "LessonBuildFailed");
  assert.equal(ko.options.headers.aggregateId, "b-2");
  for (const p of [ok, ko]) assert.ok(validators.headers(p.options.headers), JSON.stringify(validators.headers.errors));
  assert.deepEqual(JSON.parse(ok.content.toString()), completed.event);
});

test("a nacked or unroutable publish rejects, so the delivery is not acked", async () => {
  await assert.rejects(new ResultPublisher(fakeChannel("nack").channel).publish(completed), /nacked/);
  await assert.rejects(new ResultPublisher(fakeChannel("return").channel).publish(completed), /unroutable/);
});

test("the topology is the contract's, and the queue is declared with its dead-letter queue", async () => {
  assert.deepEqual(TOPOLOGY, {
    requestExchange: "learning.events.exchange", requestKey: "learning.lesson.build.requested", queue: "render.lesson-build.queue",
    deadLetterExchange: "dlx.exchange", deadLetterKey: "render.lesson-build.dlq", deadLetterQueue: "render.lesson-build.dlq",
    resultExchange: "cinx.domain.events", completedKey: "render.lesson.build.completed", failedKey: "render.lesson.build.failed",
    progressKey: "render.lesson.build.progress", cancelKey: "learning.lesson.build.cancel.requested",
  });
  const calls: string[] = [];
  const record = (name: string) => async (...args: unknown[]) => { calls.push(`${name} ${args.map((a) => JSON.stringify(a)).join(" ")}`); };
  await declareQueue({ assertExchange: record("exchange"), assertQueue: record("queue"), bindQueue: record("bind") });
  assert.ok(calls.includes('queue "render.lesson-build.queue" {"durable":true,"arguments":{"x-dead-letter-exchange":"dlx.exchange","x-dead-letter-routing-key":"render.lesson-build.dlq"}}'), calls.join("\n"));
  assert.ok(calls.includes('bind "render.lesson-build.queue" "learning.events.exchange" "learning.lesson.build.requested"'));
  assert.ok(calls.includes('bind "render.lesson-build.dlq" "dlx.exchange" "render.lesson-build.dlq"'));
});

test("a cancel request names its build in {buildId}; anything else is ignored", () => {
  assert.equal(parseCancel(Buffer.from('{"buildId":"b-9"}')), "b-9");
  for (const bad of ['{"buildId":""}', '{"buildId":7}', "[]", "null", "not json", "{}"]) assert.equal(parseCancel(Buffer.from(bad)), null, bad);
});

test("the cancel queue is private to the worker and bound to the cancel key on the request exchange", async () => {
  const calls: string[] = [];
  const queue = await declareCancelQueue({
    assertQueue: async (name, options) => { calls.push(`queue ${JSON.stringify(name)} ${JSON.stringify(options)}`); return { queue: "amq.gen-1" }; },
    bindQueue: async (q, exchange, key) => { calls.push(`bind ${q} ${exchange} ${key}`); },
  });
  assert.equal(queue, "amq.gen-1");
  assert.deepEqual(calls, ['queue "" {"exclusive":true,"durable":false,"autoDelete":true}', "bind amq.gen-1 learning.events.exchange learning.lesson.build.cancel.requested"]);
});

test("progress goes out on cinx.domain.events as LessonBuildProgress and the contract accepts it", async () => {
  const { channel, sent } = fakeChannel("confirm");
  await new ResultPublisher(channel).publishEvent("render.lesson.build.progress", "LessonBuildProgress", "LessonBuild", "b-1", { buildId: "b-1", percent: 42, renderedSeconds: 7 });
  assert.equal(sent[0].key, "render.lesson.build.progress");
  assert.equal(sent[0].options.headers.eventType, "LessonBuildProgress");
  assert.ok(validators.progress(JSON.parse(sent[0].content.toString())), JSON.stringify(validators.progress.errors));
});
