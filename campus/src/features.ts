import { entitlementSnapshot } from "./internal.js";

/** What a user's plan allows on the campus, read from commerce's entitlement snapshot. */
export interface CampusPlan {
  host: boolean;
  /** People at once in the user's zone, the owner included. */
  capacity: number;
  quizSessions: number;
  eventsScheduled: number;
  lectureHall: boolean;
  leaderboard: boolean;
  club: ClubPlan;
}

/** What the plan allows for learner clubs; `quizPerDay` is null when unlimited. */
export interface ClubPlan {
  create: number;
  /** People at once in each of the user's clubs, the owner included. */
  capacity: number;
  quizPerDay: number | null;
  lecture: boolean;
  private: boolean;
}

type Feature = { key?: unknown; enabled?: unknown; limit?: unknown; unlimited?: unknown };

// an unlimited cap still needs a number for a room's seat count
const MAX_CAPACITY = 200;
// an unlimited club allowance still needs a number the client can show
const MAX_CLUBS = 100;
const CACHE_MS = 60_000;

/** Pure: maps the snapshot's `features` list to the campus keys; a missing key means not granted. */
export function campusPlan(snapshot: { features?: unknown } | null | undefined): CampusPlan {
  const byKey = new Map<string, Feature>();
  for (const f of Array.isArray(snapshot?.features) ? (snapshot.features as Feature[]) : []) {
    if (typeof f?.key === "string") byKey.set(f.key, f);
  }
  const on = (key: string) => byKey.get(key)?.enabled === true;
  const amount = (key: string) => {
    const f = byKey.get(key);
    if (!f || f.enabled !== true) return 0;
    if (f.unlimited === true) return Infinity;
    return typeof f.limit === "number" && f.limit > 0 ? f.limit : 0;
  };
  return {
    host: on("campus.zone.host"),
    capacity: Math.min(MAX_CAPACITY, amount("campus.zone.capacity")),
    quizSessions: amount("campus.quiz.sessions"),
    eventsScheduled: amount("campus.events.scheduled"),
    lectureHall: on("campus.lecture-hall"),
    leaderboard: on("campus.leaderboard"),
    club: {
      create: Math.min(MAX_CLUBS, amount("campus.club.create")),
      capacity: Math.min(MAX_CAPACITY, amount("campus.club.capacity")),
      quizPerDay: Number.isFinite(amount("campus.club.quiz")) ? amount("campus.club.quiz") : null,
      lecture: on("campus.club.lecture"),
      private: on("campus.club.private"),
    },
  };
}

// one entry per user seen in the last minute; cleared whole at the cap, as the unlock cache in seasons.ts is
const CACHE_MAX = 5000;
const cache = new Map<string, { plan: CampusPlan; until: number }>();

/** The user's campus plan, cached for a minute: a plan change reaches a room that opens after it. */
export async function planOf(userId: string) {
  const hit = cache.get(userId);
  if (hit && hit.until > Date.now()) return hit.plan;
  const plan = campusPlan(await entitlementSnapshot(userId));
  if (cache.size >= CACHE_MAX) cache.clear();
  cache.set(userId, { plan, until: Date.now() + CACHE_MS });
  return plan;
}
