import assert from "node:assert/strict";
import { test } from "node:test";
import { activityRows } from "../src/activity.ts";

test("TC-CMP-06-01 each activity becomes one v1 outbox row whose eventId is the row id", () => {
  const now = new Date("2026-11-02T10:00:00Z");
  const rows = activityRows([
    { userId: "u-1", zoneId: "z-1", activity: "QUIZ_GAME", correct: 3, total: 5 },
    { userId: "u-2", zoneId: "z-1", activity: "LECTURE", minutes: 25 },
  ], now);
  assert.equal(rows.length, 2);
  assert.equal(rows[0].routingKey, "campus.activity.completed");
  assert.equal(rows[0].eventVersion, 1);
  assert.equal(rows[0].status, "PENDING");
  assert.deepEqual(rows[0].payload, { eventId: rows[0].id, userId: "u-1", zoneId: "z-1", activity: "QUIZ_GAME", correct: 3, total: 5, occurredAt: "2026-11-02T10:00:00.000Z" });
  assert.notEqual(rows[0].id, rows[1].id);
  assert.equal(rows[1].aggregateId, "z-1");
});
