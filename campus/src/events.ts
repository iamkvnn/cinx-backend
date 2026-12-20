import { randomUUID } from "node:crypto";
import { and, asc, eq, exists, gt, inArray, isNull, lte, sql } from "drizzle-orm";
import { db } from "./db/client.js";
import { eventReminder, outbox, scheduledEvent, zone } from "./db/schema.js";

export type ScheduledEvent = typeof scheduledEvent.$inferSelect;

/** Recipients per outbox message: a notice to a large audience goes out as several messages. */
export const RECIPIENTS_PER_MESSAGE = 500;
/** How long before an event starts the reminder goes out. */
export const REMIND_BEFORE_MS = 15 * 60_000;
const REMINDER_TICK_MS = 60_000;
const REMINDER_BATCH = 100;

type Notice = "campus.event.scheduled" | "campus.event.reminder.due" | "campus.event.changed" | "campus.event.cancelled";
const EVENT_TYPE: Record<Notice, string> = {
  "campus.event.scheduled": "CampusEventScheduled",
  "campus.event.reminder.due": "CampusEventReminderDue",
  "campus.event.changed": "CampusEventChanged",
  "campus.event.cancelled": "CampusEventCancelled",
};

// ---- pure rules -----------------------------------------------------------------------------------------------------

/** The items in runs of at most `size`, in order. */
export function chunk<T>(items: readonly T[], size = RECIPIENTS_PER_MESSAGE): T[][] {
  const runs: T[][] = [];
  for (let i = 0; i < items.length; i += size) runs.push(items.slice(i, i + size));
  return runs;
}

/** The start times the reminder timer serves at `now`: after now, and at most 15 minutes ahead. */
export function reminderWindow(now: Date) {
  return { after: now, until: new Date(now.getTime() + REMIND_BEFORE_MS) };
}

/** Whether an event starting at `startsAt` is due its reminder at `now`: `startsAt - 15 min <= now < startsAt`. */
export function reminderDue(startsAt: Date, now: Date) {
  const w = reminderWindow(now);
  return startsAt.getTime() > w.after.getTime() && startsAt.getTime() <= w.until.getTime();
}

/** Whether a learner may still ring the bell: the event has not started and its reminder has not gone out. */
export function reminderOpen(e: Pick<ScheduledEvent, "startsAt" | "reminderSentAt">, now: Date) {
  return e.reminderSentAt === null && e.startsAt.getTime() > now.getTime();
}

/**
 * The v1 outbox rows for one notice about a campus event, one per 500 distinct recipients; each row is its own message
 * (its id is the `eventId` header). The payload's `eventId` is the campus event's id.
 */
export function noticeRows(routingKey: Notice, fields: { eventId: string } & Record<string, unknown>, recipientIds: readonly string[], now: Date) {
  return chunk([...new Set(recipientIds)]).map((recipients) => ({
    id: randomUUID(),
    eventType: EVENT_TYPE[routingKey],
    eventVersion: 1,
    routingKey,
    aggregateType: "CampusEvent",
    aggregateId: fields.eventId,
    payload: { ...fields, recipientIds: recipients, occurredAt: now.toISOString() },
    occurredAt: now,
    status: "PENDING",
    attempts: 0,
    nextAttemptAt: now,
  }));
}

/**
 * `campus.event.scheduled` to the instructor's learners (or one course's, for an event about a course); the instructor is
 * never told about their own event. `courseId` and `courseTitle` are there only for an event about a course.
 */
export function scheduledRows(e: ScheduledEvent, zoneTitle: string, learnerIds: readonly string[], now: Date) {
  return noticeRows("campus.event.scheduled", {
    eventId: e.id, zoneId: e.zoneId, zoneTitle, instructorId: e.ownerId, title: e.title, kind: e.kind,
    startsAt: e.startsAt.toISOString(), endsAt: e.endsAt.toISOString(),
    ...(e.courseId ? { courseId: e.courseId, courseTitle: e.courseTitle ?? "" } : {}),
  }, learnerIds.filter((id) => id !== e.ownerId), now);
}

export function reminderRows(e: ScheduledEvent, zoneTitle: string, userIds: readonly string[], now: Date) {
  return noticeRows("campus.event.reminder.due", {
    eventId: e.id, zoneId: e.zoneId, zoneTitle, title: e.title, kind: e.kind, startsAt: e.startsAt.toISOString(),
  }, userIds, now);
}

/** `campus.event.changed` with the event as it is now, to whoever rang the bell. */
export function changedRows(e: ScheduledEvent, zoneTitle: string, userIds: readonly string[], now: Date) {
  return noticeRows("campus.event.changed", {
    eventId: e.id, zoneId: e.zoneId, zoneTitle, title: e.title, kind: e.kind, startsAt: e.startsAt.toISOString(),
  }, userIds, now);
}

export function cancelledRows(e: ScheduledEvent, zoneTitle: string, userIds: readonly string[], now: Date) {
  return noticeRows("campus.event.cancelled", {
    eventId: e.id, zoneId: e.zoneId, zoneTitle, title: e.title, startsAt: e.startsAt.toISOString(),
  }, userIds, now);
}

// ---- rows -----------------------------------------------------------------------------------------------------------

/** Inserts the event and, in the same transaction, the notices to the instructor's learners (none for an empty list). */
export async function insertEvent(
  e: Omit<ScheduledEvent, "id" | "status" | "createdAt" | "reminderSentAt">, zoneTitle: string, learnerIds: readonly string[], now = new Date(),
) {
  const row: ScheduledEvent = { ...e, id: randomUUID(), status: "SCHEDULED", createdAt: now, reminderSentAt: null };
  const notices = scheduledRows(row, zoneTitle, learnerIds, now);
  await db.transaction(async (tx) => {
    await tx.insert(scheduledEvent).values(row);
    if (notices.length) await tx.insert(outbox).values(notices);
  });
  return row;
}

export async function findEvent(id: string) {
  const [row] = await db.select().from(scheduledEvent).where(eq(scheduledEvent.id, id)).limit(1);
  return row ?? null;
}

type EventChange = Pick<ScheduledEvent, "title" | "kind" | "startsAt" | "endsAt">;

/** Whether saving `change` alters the event the learners were told about. */
export function eventChanged(e: EventChange, change: EventChange) {
  return e.title !== change.title || e.kind !== change.kind
    || e.startsAt.getTime() !== change.startsAt.getTime() || e.endsAt.getTime() !== change.endsAt.getTime();
}

/**
 * Changes a scheduled event's title, kind and time; a new start earns the reminder again. Whoever rang the bell is told
 * in the same transaction when something changed. False if it is no longer scheduled.
 */
export async function updateEvent(e: ScheduledEvent, change: EventChange, zoneTitle = "", now = new Date()) {
  const moved = change.startsAt.getTime() !== e.startsAt.getTime();
  return db.transaction(async (tx) => {
    const [result] = await tx.update(scheduledEvent)
      .set({ ...change, ...(moved ? { reminderSentAt: null } : {}) })
      .where(and(eq(scheduledEvent.id, e.id), eq(scheduledEvent.status, "SCHEDULED")));
    if (result.affectedRows !== 1) return false;
    if (!eventChanged(e, change)) return true;
    const reminded = await tx.select({ userId: eventReminder.userId }).from(eventReminder).where(eq(eventReminder.eventId, e.id)).for("share");
    const notices = changedRows({ ...e, ...change }, zoneTitle, reminded.map((r) => r.userId), now);
    if (notices.length) await tx.insert(outbox).values(notices);
    return true;
  });
}

/** Cancels a scheduled event and, in the same transaction, tells whoever set a reminder. False if it was not scheduled. */
export async function cancelEvent(e: ScheduledEvent, zoneTitle: string, now = new Date()) {
  return db.transaction(async (tx) => {
    const [result] = await tx.update(scheduledEvent).set({ status: "CANCELLED" })
      .where(and(eq(scheduledEvent.id, e.id), eq(scheduledEvent.status, "SCHEDULED")));
    if (result.affectedRows !== 1) return false;
    const reminded = await tx.select({ userId: eventReminder.userId }).from(eventReminder).where(eq(eventReminder.eventId, e.id)).for("share");
    const notices = cancelledRows(e, zoneTitle, reminded.map((r) => r.userId), now);
    if (notices.length) await tx.insert(outbox).values(notices);
    return true;
  });
}

/** Scheduled events that have not ended, soonest first. */
export async function upcomingEvents(now = new Date(), limit = 30) {
  return db.select().from(scheduledEvent)
    .where(and(eq(scheduledEvent.status, "SCHEDULED"), gt(scheduledEvent.endsAt, now)))
    .orderBy(asc(scheduledEvent.startsAt)).limit(limit);
}

/** The zone's event that is live now, else its next one starting within a day. */
export async function currentEventOf(zoneId: string, now = new Date()) {
  const [row] = await db.select().from(scheduledEvent)
    .where(and(eq(scheduledEvent.zoneId, zoneId), eq(scheduledEvent.status, "SCHEDULED"), gt(scheduledEvent.endsAt, now),
      lte(scheduledEvent.startsAt, new Date(now.getTime() + 86_400_000))))
    .orderBy(asc(scheduledEvent.startsAt)).limit(1);
  return row ?? null;
}

// ---- reminders ------------------------------------------------------------------------------------------------------

export type SetReminder = "ok" | "not-found" | "closed";

/**
 * Rings the bell on an event for a user; ringing twice is fine. The shared lock on the event row makes the reminder
 * timer's claim wait for this insert, so a reminder set just in time is still sent.
 */
export async function setReminder(eventId: string, userId: string, now = new Date()): Promise<SetReminder> {
  return db.transaction(async (tx) => {
    const [e] = await tx.select().from(scheduledEvent).where(eq(scheduledEvent.id, eventId)).limit(1).for("share");
    if (!e || e.status !== "SCHEDULED") return "not-found";
    if (!reminderOpen(e, now)) return "closed";
    await tx.insert(eventReminder).ignore().values({ eventId, userId, createdAt: now });
    return "ok";
  });
}

export async function removeReminder(eventId: string, userId: string) {
  await db.delete(eventReminder).where(and(eq(eventReminder.eventId, eventId), eq(eventReminder.userId, userId)));
}

/** Which of the events the user set a reminder for. */
export async function remindedAmong(userId: string, eventIds: readonly string[]) {
  if (!eventIds.length) return new Set<string>();
  const rows = await db.select({ eventId: eventReminder.eventId }).from(eventReminder)
    .where(and(eq(eventReminder.userId, userId), inArray(eventReminder.eventId, [...eventIds])));
  return new Set(rows.map((r) => r.eventId));
}

/**
 * Queues the reminders that are due, each event in its own transaction: setting `reminder_sent_at` claims it, so an
 * overlapping tick or another instance writes nothing twice. Returns how many events were reminded.
 */
export async function sendDueReminders(now = new Date()) {
  const w = reminderWindow(now);
  const due = await db.select({ e: scheduledEvent, zoneTitle: zone.title }).from(scheduledEvent)
    .innerJoin(zone, eq(zone.id, scheduledEvent.zoneId))
    .where(and(eq(scheduledEvent.status, "SCHEDULED"), isNull(scheduledEvent.reminderSentAt),
      gt(scheduledEvent.startsAt, w.after), lte(scheduledEvent.startsAt, w.until),
      exists(db.select({ one: sql`1` }).from(eventReminder).where(eq(eventReminder.eventId, scheduledEvent.id)))))
    .orderBy(asc(scheduledEvent.startsAt)).limit(REMINDER_BATCH);
  let reminded = 0;
  for (const { e, zoneTitle } of due) {
    if (!reminderDue(e.startsAt, now)) continue;
    reminded += await db.transaction(async (tx) => {
      const [claim] = await tx.update(scheduledEvent).set({ reminderSentAt: now })
        .where(and(eq(scheduledEvent.id, e.id), eq(scheduledEvent.status, "SCHEDULED"), isNull(scheduledEvent.reminderSentAt)));
      if (claim.affectedRows !== 1) return 0;
      // a locking read sees a reminder committed while this claim waited for its lock
      const users = await tx.select({ userId: eventReminder.userId }).from(eventReminder).where(eq(eventReminder.eventId, e.id)).for("share");
      const notices = reminderRows(e, zoneTitle, users.map((u) => u.userId), now);
      if (notices.length) await tx.insert(outbox).values(notices);
      return notices.length ? 1 : 0;
    });
  }
  return reminded;
}

let reminderTimer: ReturnType<typeof setInterval> | null = null;
let reminding = false;

async function runReminders() {
  if (reminding) return;
  reminding = true;
  try {
    const n = await sendDueReminders();
    if (n) console.log(`event reminders: queued for ${n} event(s)`);
  } catch (err) {
    // database away: the events stay unclaimed and the next tick tries again
    console.warn(`event reminders: ${(err as Error)?.message ?? err}`);
  } finally {
    reminding = false;
  }
}

/** Looks for due reminders every minute; every instance may run it, the claim on `reminder_sent_at` keeps it single. */
export function startReminderTimer() {
  reminderTimer ??= setInterval(() => void runReminders(), REMINDER_TICK_MS);
}

export function stopReminderTimer() {
  if (reminderTimer) clearInterval(reminderTimer);
  reminderTimer = null;
}
