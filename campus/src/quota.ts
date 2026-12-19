import { and, eq, lt, sql } from "drizzle-orm";
import { db } from "./db/client.js";
import { quotaUsage } from "./db/schema.js";

/** How often a quota resets: the Vietnam calendar month (`CALENDAR_MONTH`) or the Vietnam day (`CALENDAR_DAY`). */
export type QuotaWindow = "month" | "day";

// Vietnam has no daylight saving, so a fixed +07:00 offset is exact.
const VIETNAM_OFFSET_MS = 7 * 60 * 60 * 1000;

/** The period a use counts in: `YYYY-MM` for a month, `YYYY-MM-DD` for a day, in Vietnam time. */
export function periodOf(now: Date, window: QuotaWindow = "month") {
  return new Date(now.getTime() + VIETNAM_OFFSET_MS).toISOString().slice(0, window === "day" ? 10 : 7);
}

/**
 * Spends one use of `featureKey` for `ownerId` if the current period's count is below `limit`; the conditional UPDATE
 * makes two concurrent starts unable to both take the last use.
 */
export async function spend(ownerId: string, featureKey: string, limit: number, now = new Date(), window: QuotaWindow = "month") {
  if (limit <= 0) return false;
  const period = periodOf(now, window);
  await db.insert(quotaUsage).ignore().values({ ownerId, featureKey, period, used: 0 });
  const where = and(eq(quotaUsage.ownerId, ownerId), eq(quotaUsage.featureKey, featureKey), eq(quotaUsage.period, period));
  const [result] = await db.update(quotaUsage)
    .set({ used: sql`${quotaUsage.used} + 1` })
    .where(Number.isFinite(limit) ? and(where, lt(quotaUsage.used, limit)) : where);
  return result.affectedRows === 1;
}

export async function usedThisPeriod(ownerId: string, featureKey: string, now = new Date(), window: QuotaWindow = "month") {
  const [row] = await db.select({ used: quotaUsage.used }).from(quotaUsage)
    .where(and(eq(quotaUsage.ownerId, ownerId), eq(quotaUsage.featureKey, featureKey), eq(quotaUsage.period, periodOf(now, window))));
  return row?.used ?? 0;
}
