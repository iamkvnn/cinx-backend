import assert from "node:assert/strict";
import { test } from "node:test";
import { cancelledRows, changedRows, chunk, eventChanged, reminderDue, reminderOpen, reminderRows, scheduledRows, type ScheduledEvent } from "../src/events.ts";

const now = new Date("2026-11-13T12:00:00Z");
const event: ScheduledEvent = {
  id: "ev-1", zoneId: "z-1", ownerId: "ins-1", title: "Chữa bài SQL", kind: "lecture",
  startsAt: new Date("2026-11-13T13:00:00Z"), endsAt: new Date("2026-11-13T14:00:00Z"),
  status: "SCHEDULED", createdAt: now, reminderSentAt: null, courseId: null, courseTitle: null,
};
const ids = (n: number) => Array.from({ length: n }, (_, i) => `u-${i}`);
const minutes = (m: number) => new Date(now.getTime() + m * 60_000);

test("chunk keeps the order and caps each run", () => {
  assert.deepEqual(chunk([1, 2, 3, 4, 5], 2), [[1, 2], [3, 4], [5]]);
  assert.deepEqual(chunk([], 2), []);
  assert.equal(chunk(ids(1000)).length, 2);
  assert.equal(chunk(ids(1001)).at(-1)!.length, 1);
});

test("a schedule notice carries at most 500 learners per message, each message with its own id", () => {
  const rows = scheduledRows(event, "Phòng thí nghiệm Dữ liệu", ids(1200), now);
  assert.deepEqual(rows.map((r) => (r.payload as { recipientIds: string[] }).recipientIds.length), [500, 500, 200]);
  assert.equal(new Set(rows.map((r) => r.id)).size, 3);
  assert.ok(rows.every((r) => r.routingKey === "campus.event.scheduled" && r.eventVersion === 1 && r.aggregateId === "ev-1"));
});

test("the schedule notice leaves out the instructor and duplicates, and nobody means no row", () => {
  const [row] = scheduledRows(event, "Phòng thí nghiệm Dữ liệu", ["u-1", "ins-1", "u-1", "u-2"], now);
  assert.deepEqual(row.payload, {
    eventId: "ev-1", zoneId: "z-1", zoneTitle: "Phòng thí nghiệm Dữ liệu", instructorId: "ins-1", title: "Chữa bài SQL", kind: "lecture",
    startsAt: "2026-11-13T13:00:00.000Z", endsAt: "2026-11-13T14:00:00.000Z", recipientIds: ["u-1", "u-2"], occurredAt: "2026-11-13T12:00:00.000Z",
  });
  assert.equal(scheduledRows(event, "Z", ["ins-1"], now).length, 0);
});

test("an event about a course names it in the schedule notice", () => {
  const [row] = scheduledRows({ ...event, courseId: "c-1", courseTitle: "SQL nâng cao" }, "Z", ["u-1"], now);
  assert.equal((row.payload as { courseId?: string }).courseId, "c-1");
  assert.equal((row.payload as { courseTitle?: string }).courseTitle, "SQL nâng cao");
  assert.equal("courseId" in scheduledRows(event, "Z", ["u-1"], now)[0].payload, false);
});

test("reminder and cancellation notices carry the contract's fields", () => {
  const [due] = reminderRows(event, "Z", ["u-1"], now);
  assert.equal(due.routingKey, "campus.event.reminder.due");
  assert.equal(due.eventType, "CampusEventReminderDue");
  assert.deepEqual(Object.keys(due.payload), ["eventId", "zoneId", "zoneTitle", "title", "kind", "startsAt", "recipientIds", "occurredAt"]);
  const [cancelled] = cancelledRows(event, "Z", ["u-1"], now);
  assert.equal(cancelled.routingKey, "campus.event.cancelled");
  assert.deepEqual(Object.keys(cancelled.payload), ["eventId", "zoneId", "zoneTitle", "title", "startsAt", "recipientIds", "occurredAt"]);
  assert.equal(cancelledRows(event, "Z", [], now).length, 0);
});

test("a change notice carries the event as it is now to whoever rang the bell", () => {
  const edited = { ...event, title: "Chữa bài SQL buổi 2", startsAt: new Date("2026-11-13T15:00:00Z") };
  const [row] = changedRows(edited, "Z", ["u-1", "u-1", "u-2"], now);
  assert.equal(row.routingKey, "campus.event.changed");
  assert.equal(row.eventType, "CampusEventChanged");
  assert.deepEqual(row.payload, {
    eventId: "ev-1", zoneId: "z-1", zoneTitle: "Z", title: "Chữa bài SQL buổi 2", kind: "lecture",
    startsAt: "2026-11-13T15:00:00.000Z", recipientIds: ["u-1", "u-2"], occurredAt: "2026-11-13T12:00:00.000Z",
  });
  assert.equal(changedRows(edited, "Z", [], now).length, 0);
});

test("an edit counts as a change only when the title, kind or time differ", () => {
  const same = { title: event.title, kind: event.kind, startsAt: new Date(event.startsAt), endsAt: new Date(event.endsAt) };
  assert.equal(eventChanged(event, same), false);
  assert.equal(eventChanged(event, { ...same, title: "Khác" }), true);
  assert.equal(eventChanged(event, { ...same, kind: "quiz" }), true);
  assert.equal(eventChanged(event, { ...same, startsAt: minutes(120) }), true);
  assert.equal(eventChanged(event, { ...same, endsAt: minutes(180) }), true);
});

test("TC-CMP-08-02 the reminder is due from 15 minutes before the start until the start", () => {
  assert.equal(reminderDue(minutes(16), now), false);
  assert.equal(reminderDue(minutes(15), now), true);
  assert.equal(reminderDue(minutes(1), now), true);
  assert.equal(reminderDue(now, now), false);
  assert.equal(reminderDue(minutes(-5), now), false);
});

test("TC-CMP-08-02 the bell can be rung until the event starts or its reminder has gone out", () => {
  assert.equal(reminderOpen({ startsAt: minutes(10), reminderSentAt: null }, now), true);
  assert.equal(reminderOpen({ startsAt: minutes(10), reminderSentAt: now }, now), false);
  assert.equal(reminderOpen({ startsAt: now, reminderSentAt: null }, now), false);
});
