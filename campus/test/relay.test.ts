import assert from "node:assert/strict";
import { test } from "node:test";
import { publishBatch } from "../src/relay.ts";

type Row = Parameters<typeof publishBatch>[1][number];

const row = (id: string): Row => ({
  id, routingKey: "campus.test", eventType: "Test", eventVersion: 1, aggregateType: "Test", aggregateId: "a-1",
  payload: { id }, occurredAt: new Date("2026-11-30T00:00:00Z"), status: "PENDING", attempts: 0, nextAttemptAt: new Date(), publishedAt: null, lastError: null,
} as Row);

/** A confirm channel that acks every message except those in `nack`, and waits for confirms once. */
function fakeChannel(nack: string[] = [], waitFails = false) {
  const calls = { publish: 0, waits: 0 };
  return {
    calls,
    publish(_x: string, _k: string, _c: Buffer, opts: { messageId?: string }, cb: (err: Error | null) => void) {
      calls.publish++;
      queueMicrotask(() => cb(nack.includes(opts.messageId ?? "") ? new Error("nacked") : null));
      return true;
    },
    async waitForConfirms() {
      calls.waits++;
      await Promise.resolve();
      if (waitFails) throw new Error("nacked");
    },
  };
}

test("a batch is confirmed once, not once per row", async () => {
  const ch = fakeChannel();
  const out = await publishBatch(ch as never, [row("1"), row("2"), row("3")]);
  assert.equal(ch.calls.publish, 3);
  assert.equal(ch.calls.waits, 1);
  assert.deepEqual(out.published.map((r) => r.id), ["1", "2", "3"]);
  assert.equal(out.failed.length, 0);
});

test("a nacked row fails alone; the rest of the batch is published", async () => {
  const ch = fakeChannel(["2"], true);
  const out = await publishBatch(ch as never, [row("1"), row("2"), row("3")]);
  assert.deepEqual(out.published.map((r) => r.id), ["1", "3"]);
  assert.deepEqual(out.failed.map((f) => f.row.id), ["2"]);
});

test("rows that never got a confirm fail with the batch error", async () => {
  const ch = { publish: () => true, waitForConfirms: async () => { throw new Error("channel closed"); } };
  const out = await publishBatch(ch as never, [row("1")]);
  assert.equal(out.published.length, 0);
  assert.equal((out.failed[0].err as Error).message, "channel closed");
});
