import { randomUUID } from "node:crypto";
import { and, eq, gte, sql } from "drizzle-orm";
import { db } from "./db/client.js";
import { outbox } from "./db/schema.js";
import { unlockSeasonal } from "./seasons.js";

export type ActivityKind = "QUIZ_GAME" | "LECTURE";

export interface Activity {
  userId: string;
  zoneId: string;
  activity: ActivityKind;
  correct?: number;
  total?: number;
  minutes?: number;
}

/** Pure: the outbox rows for `campus.activity.completed` v1, one per learner; eventId equals the row id. */
export function activityRows(items: Activity[], now: Date) {
  return items.map((a) => {
    const id = randomUUID();
    return {
      id,
      eventType: "CampusActivityCompleted",
      eventVersion: 1,
      routingKey: "campus.activity.completed",
      aggregateType: "CampusZone",
      aggregateId: a.zoneId,
      payload: { eventId: id, ...a, occurredAt: now.toISOString() },
      occurredAt: now,
      status: "PENDING",
      attempts: 0,
      nextAttemptAt: now,
    };
  });
}

/**
 * Writes the activities to the outbox in one statement, so a game's results are recorded together or not at all; a
 * credited activity during a season then unlocks that season's accessories.
 */
export async function recordActivities(items: Activity[], now = new Date()) {
  if (!items.length) return;
  await db.insert(outbox).values(activityRows(items, now));
  // the credit is already recorded; a failed unlock only loses the accessory, so it is logged, not thrown
  await unlockSeasonal(items.map((a) => a.userId), now).catch((err) => console.error("campus seasonal unlock not stored", err));
}

/** Average learners per quiz game in a zone this UTC month, from the recorded results (one game's rows share `occurredAt`). */
export async function avgQuizPlayers(zoneId: string, now = new Date()) {
  const monthStart = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), 1));
  const [row] = await db.select({ players: sql<number>`count(*)`, games: sql<number>`count(distinct ${outbox.occurredAt})` }).from(outbox)
    .where(and(eq(outbox.eventType, "CampusActivityCompleted"), eq(outbox.aggregateId, zoneId), gte(outbox.occurredAt, monthStart),
      sql`json_unquote(json_extract(${outbox.payload}, '$.activity')) = 'QUIZ_GAME'`));
  const games = Number(row?.games ?? 0);
  return games ? Math.round(Number(row.players) / games) : 0;
}
