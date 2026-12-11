import { eq } from "drizzle-orm";
import { config } from "./config.js";
import { db } from "./db/client.js";
import { season, userUnlock } from "./db/schema.js";
import { isSeasonalAccessory, type Look } from "./rooms/rules.js";

/** A festive season as stored: its window is half-open, `[startsAt, endsAt)`. */
export interface Season {
  code: string;
  nameVi: string;
  nameEn: string;
  startsAt: Date;
  endsAt: Date;
  accessories: string[];
}

/** The season whose window holds `now`; when windows overlap, the one that started last. */
export function seasonAt(seasons: readonly Season[], now: Date): Season | null {
  const t = now.getTime();
  let found: Season | null = null;
  for (const s of seasons) {
    if (s.startsAt.getTime() <= t && t < s.endsAt.getTime() && (!found || s.startsAt > found.startsAt)) found = s;
  }
  return found;
}

/** The season in force: an override code (development only, never in production) wins over the calendar. */
export function pickSeason(seasons: readonly Season[], now: Date, override: string, production: boolean): Season | null {
  if (override && !production) {
    const forced = seasons.find((s) => s.code === override);
    if (forced) return forced;
  }
  return seasonAt(seasons, now);
}

/** A season as the API returns it, named in English when the caller's `Accept-Language` prefers it, else Vietnamese. */
export function seasonView(s: Season, acceptLanguage = "") {
  const en = /^\s*en\b/i.test(acceptLanguage);
  return { code: s.code, name: en ? s.nameEn : s.nameVi, startsAt: s.startsAt.toISOString(), endsAt: s.endsAt.toISOString(), accessories: s.accessories };
}

/** The `user_unlock` rows a credited activity writes: each user gets each of the season's accessories. */
export function unlockRows(userIds: readonly string[], s: Season, now: Date) {
  const rows: { userId: string; item: string; seasonCode: string; unlockedAt: Date }[] = [];
  for (const userId of new Set(userIds)) for (const item of s.accessories) rows.push({ userId, item, seasonCode: s.code, unlockedAt: now });
  return rows;
}

// seasons change only with a migration; five minutes keeps a window's edge close enough
const SEASONS_TTL = 5 * 60_000;
let seasonsCache: { at: number; list: Promise<Season[]> } | null = null;

function allSeasons(): Promise<Season[]> {
  const now = Date.now();
  if (!seasonsCache || now - seasonsCache.at > SEASONS_TTL) {
    const list = db.select().from(season).then((rows) => rows.map((r) => ({ ...r, accessories: Array.isArray(r.accessories) ? r.accessories : [] })));
    // a failed read is not kept, so the next call tries again
    list.catch(() => {
      if (seasonsCache?.list === list) seasonsCache = null;
    });
    seasonsCache = { at: now, list };
  }
  return seasonsCache.list;
}

export async function currentSeason(now = new Date()): Promise<Season | null> {
  return pickSeason(await allSeasons(), now, config.seasonOverride, config.production);
}

// a user's unlocks, read at most once a minute; looks on join read them on every room entry
const UNLOCKS_TTL = 60_000;
const UNLOCKS_MAX = 5000;
const unlockCache = new Map<string, { at: number; items: Set<string> }>();

/** What is cached for the user right now, without a read; undefined when unknown or stale. */
export function knownUnlocks(userId: string): ReadonlySet<string> | undefined {
  const hit = unlockCache.get(userId);
  return hit && Date.now() - hit.at < UNLOCKS_TTL ? hit.items : undefined;
}

/** Every seasonal accessory the user has unlocked, in any season. */
export async function unlocksOf(userId: string): Promise<Set<string>> {
  const known = knownUnlocks(userId);
  if (known) return new Set(known);
  const rows = await db.select({ item: userUnlock.item }).from(userUnlock).where(eq(userUnlock.userId, userId));
  const items = new Set(rows.map((r) => r.item));
  if (unlockCache.size >= UNLOCKS_MAX) unlockCache.clear();
  unlockCache.set(userId, { at: Date.now(), items });
  return new Set(items);
}

/** Unlocks the current season's accessories for users whose activity was credited; the first unlock of an item stays. */
export async function unlockSeasonal(userIds: readonly string[], now = new Date()) {
  if (!userIds.length) return;
  const s = await currentSeason(now);
  if (!s || !s.accessories.length) return;
  await db.insert(userUnlock).ignore().values(unlockRows(userIds, s, now));
  for (const id of userIds) unlockCache.delete(id);
}

/**
 * The seasonal accessory a joining player asked for but was not known to own when the look was sanitised: resolves to
 * it once the user's unlocks confirm it, else to null. Never rejects.
 */
export async function confirmSeasonal(raw: unknown, accepted: Look, userId: string): Promise<string | null> {
  const r = (raw ?? {}) as { accessory?: unknown; hat?: unknown };
  const wanted = r.accessory ?? r.hat;
  if (!isSeasonalAccessory(wanted) || accepted.accessory === wanted) return null;
  try {
    return (await unlocksOf(userId)).has(wanted) ? wanted : null;
  } catch (err) {
    console.error("campus unlocks not read", err);
    return null;
  }
}
