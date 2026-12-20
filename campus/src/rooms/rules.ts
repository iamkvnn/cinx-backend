import { config } from "../config.js";
/** Room rules kept free of Colyseus so they can be tested on their own. */

/** The character look the web app offers (cinx-web `scene/look.ts`); anything else falls back to the default. */
export const SKIN_TONES = ["#f9dcc4", "#f1c27d", "#e0ac69", "#c68642", "#a5694f", "#7a4a33"] as const;
export const HAIR_STYLES = ["short", "bob", "long", "bun", "curly", "spiky", "buzz"] as const;
export const HAIR_COLORS = ["#2b2027", "#4a3226", "#8a5a3b", "#c9925a", "#e8c77d", "#b8452f", "#6b5fd6"] as const;
export const TOP_COLORS = ["#ec6a5c", "#f4b942", "#55b86a", "#4f8fe8", "#8b6cf0", "#f08fc0", "#3fb8b0", "#f2f0ea"] as const;
export const BOTTOM_COLORS = ["#2f3a56", "#4b5563", "#7c5a3a", "#1f2937", "#3f6f8f", "#e9e2d0"] as const;
/** How the top is cut; `tee` is what a look without one wears. */
export const OUTFITS = ["tee", "hoodie", "jacket", "stripes", "overalls"] as const;
/** Accessories a season unlocks (the `season` table lists which); worn only by someone who unlocked them. */
export const SEASONAL_ACCESSORIES = ["santa-hat", "antlers", "tet-turban", "mai-blossom", "grad-cap", "pencil", "star-lantern", "rabbit-ears"] as const;
export const ACCESSORIES = ["none", "cap", "beanie", "glasses", "headphones", "sprout", ...SEASONAL_ACCESSORIES] as const;
export const EMOTES = ["👋", "🎉", "👏", "❓", "😄", "🔥", "💡", "😎"] as const;

export const PLAZA_RADIUS = 40;
/** Walking speed is 5.4 m/s on the client; the margin absorbs jitter between two move messages. */
export const MAX_SPEED = 8;
export const EARSHOT = config.hearing.earshot;
export const CHAT_MAX = 120;
export const CHAT_GAP_MS = 700;
/** A new look at most this often; the look sheet saves once per edit. */
export const LOOK_GAP_MS = 2000;

export interface Look { skin: string; hair: string; hairColor: string; top: string; bottom: string; accessory: string; outfit: string }

const NOTHING_UNLOCKED: ReadonlySet<string> = new Set();

export const isSeasonalAccessory = (v: unknown): v is (typeof SEASONAL_ACCESSORIES)[number] =>
  (SEASONAL_ACCESSORIES as readonly unknown[]).includes(v);

/**
 * A look from the client made valid; a look from the first character set (`color`, `hat`) keeps its colour and hat. A
 * seasonal accessory counts only when it is in `unlocked`, otherwise the default is worn.
 */
export function sanitizeLook(raw: unknown, unlocked: ReadonlySet<string> = NOTHING_UNLOCKED): Look {
  const r = (raw ?? {}) as Partial<Look> & { color?: string; hat?: string };
  const one = (v: unknown, xs: readonly string[], d: string) => (typeof v === "string" && xs.includes(v) ? v : d);
  const accessory = one(r.accessory ?? r.hat, ACCESSORIES, "none");
  return {
    skin: one(r.skin, SKIN_TONES, SKIN_TONES[1]),
    hair: one(r.hair, HAIR_STYLES, "short"),
    hairColor: one(r.hairColor, HAIR_COLORS, HAIR_COLORS[1]),
    top: one(r.top ?? r.color, TOP_COLORS, TOP_COLORS[3]),
    bottom: one(r.bottom, BOTTOM_COLORS, BOTTOM_COLORS[0]),
    accessory: isSeasonalAccessory(accessory) && !unlocked.has(accessory) ? "none" : accessory,
    outfit: one(r.outfit, OUTFITS, "tee"),
  };
}

/** Where avatars may stand: a disc (the Plaza) or a rectangle (a zone), in room coordinates. */
export type Bounds = { kind: "disc"; r: number } | { kind: "rect"; halfX: number; halfZ: number };

export const PLAZA_BOUNDS: Bounds = { kind: "disc", r: PLAZA_RADIUS };
/** An instructor zone is 60 × 48 m with a hedge round it; avatars keep 0.6 m off the hedge. */
export const ZONE_BOUNDS: Bounds = { kind: "rect", halfX: 29.4, halfZ: 23.4 };

export function clampTo(bounds: Bounds, x: number, z: number) {
  if (bounds.kind === "rect") {
    return { x: Math.min(bounds.halfX, Math.max(-bounds.halfX, x)), z: Math.min(bounds.halfZ, Math.max(-bounds.halfZ, z)) };
  }
  const r = Math.hypot(x, z);
  return r > bounds.r ? { x: (x / r) * bounds.r, z: (z / r) * bounds.r } : { x, z };
}

/**
 * The client moves its own avatar; the server accepts a step only if it is reachable at walking speed since the last
 * accepted one, so a modified client cannot teleport.
 */
export function acceptMove(prev: { x: number; z: number; at: number }, next: { x: unknown; z: unknown }, now: number, bounds: Bounds = PLAZA_BOUNDS) {
  if (typeof next.x !== "number" || typeof next.z !== "number" || !Number.isFinite(next.x) || !Number.isFinite(next.z)) return null;
  const dt = Math.max(0.05, (now - prev.at) / 1000);
  if (Math.hypot(next.x - prev.x, next.z - prev.z) > MAX_SPEED * dt + 0.5) return null;
  return clampTo(bounds, next.x, next.z);
}

export function withinEarshot(a: { x: number; z: number }, b: { x: number; z: number }) {
  return Math.hypot(a.x - b.x, a.z - b.z) <= EARSHOT;
}

// a short starter list; production moderation needs a maintained list and a report queue
const BLOCKED = ["đm", "dm", "vcl", "vkl", "đéo", "địt", "lồn", "cặc", "fuck", "shit", "bitch"];
const BLOCKED_RE = new RegExp(`(^|[^\\p{L}])(${BLOCKED.join("|")})(?=$|[^\\p{L}])`, "giu");

/** Trims, caps the length and masks blocked words; returns null when nothing is left to send. */
export function sanitizeChat(raw: unknown, max = CHAT_MAX) {
  if (typeof raw !== "string") return null;
  const text = raw.replace(/\s+/g, " ").trim().slice(0, max);
  if (!text) return null;
  return text.replace(BLOCKED_RE, (_m, lead: string, word: string) => lead + "*".repeat([...word].length));
}

// ---- the zone's layout, in zone coordinates (the client draws the same places) ------------------------------------

export const ARENA = { x: -13, z: -3, r: 9.2 };
const LECTURE = { x: 13, z: -6 };
const STUDY_TABLES = [{ x: 5.5, z: 12 }, { x: 12, z: 13.5 }, { x: 18.5, z: 12 }];

export interface Seat { x: number; z: number; ry: number; kind: "lecture" | "study"; table: number }

/** Every seat by id: `lecture:<row>:<col>` faces the screen, `study:<table>:<n>` faces its table. */
export const ZONE_SEATS: Record<string, Seat> = (() => {
  const seats: Record<string, Seat> = {};
  for (let row = 0; row < 3; row++) {
    for (let col = 0; col < 5; col++) {
      seats[`lecture:${row}:${col}`] = { x: LECTURE.x - 5 + col * 2.5, z: LECTURE.z - 3 + row * 2.6, ry: Math.PI, kind: "lecture", table: -1 };
    }
  }
  STUDY_TABLES.forEach((t, ti) => {
    for (let k = 0; k < 4; k++) {
      const a = (k / 4) * Math.PI * 2 + Math.PI / 4;
      const x = t.x + Math.sin(a) * 1.9, z = t.z + Math.cos(a) * 1.9;
      seats[`study:${ti}:${k}`] = { x, z, ry: Math.atan2(t.x - x, t.z - z), kind: "study", table: ti };
    }
  });
  return seats;
})();
export const SEAT_REACH = 3;

/** The answer pad under a position (0–3 for A–D), or -1 off the pads or on the host's podium. */
export function padAt(x: number, z: number) {
  const dx = x - ARENA.x, dz = z - ARENA.z;
  const r = Math.hypot(dx, dz);
  if (r < 1.9 || r > 8.6) return -1;
  const a = (Math.atan2(dx, dz) + Math.PI * 2) % (Math.PI * 2);
  return Math.floor(a / (Math.PI / 2));
}

export interface QuizQuestion { question: string; options: [string, string, string, string]; answer: number }
export const QUIZ_MAX_QUESTIONS = 10;

/** Validates the host's questions: 1–10, each with text, four options and an answer 0–3; null when unusable. */
export function sanitizeQuiz(raw: unknown): QuizQuestion[] | null {
  if (!Array.isArray(raw) || raw.length < 1 || raw.length > QUIZ_MAX_QUESTIONS) return null;
  const clean = (v: unknown, max: number) => (typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, max) : "");
  const out: QuizQuestion[] = [];
  for (const q of raw as { question?: unknown; options?: unknown; answer?: unknown }[]) {
    const question = clean(q?.question, 140);
    const options = Array.isArray(q?.options) ? q.options.map((o) => clean(o, 40)) : [];
    if (!question || options.length !== 4 || options.some((o) => !o)) return null;
    if (typeof q.answer !== "number" || !Number.isInteger(q.answer) || q.answer < 0 || q.answer > 3) return null;
    out.push({ question, options: options as QuizQuestion["options"], answer: q.answer });
  }
  return out;
}

export const SLIDES_MAX = 30;

/** Keeps up to 30 http(s) image URLs, from the allowed origins when any are configured; null when one is unusable. */
export function sanitizeSlides(raw: unknown, origins: string[]): string[] | null {
  if (raw === undefined) return [];
  if (!Array.isArray(raw) || raw.length > SLIDES_MAX) return null;
  const out: string[] = [];
  for (const v of raw) {
    if (typeof v !== "string" || v.length > 1024) return null;
    let url: URL;
    try {
      url = new URL(v);
    } catch {
      return null;
    }
    if (url.protocol !== "https:" && url.protocol !== "http:") return null;
    if (origins.length && !origins.includes(url.origin)) return null;
    out.push(url.toString());
  }
  return out;
}

export const EVENT_KINDS = ["quiz", "lecture", "meetup"] as const;
export const EVENT_MAX_AHEAD_DAYS = 60;

/** Validates an event to schedule: a kind, a title, a start from now to 60 days ahead, 15–180 minutes long. */
export function validateEvent(raw: { title?: unknown; kind?: unknown; startsAt?: unknown; durationMinutes?: unknown }, now: Date) {
  const title = typeof raw.title === "string" ? raw.title.replace(/\s+/g, " ").trim().slice(0, 80) : "";
  if (!title) return { error: "title is required" } as const;
  if (!(EVENT_KINDS as readonly unknown[]).includes(raw.kind)) return { error: "kind must be quiz, lecture or meetup" } as const;
  const start = typeof raw.startsAt === "string" ? new Date(raw.startsAt) : null;
  if (!start || Number.isNaN(start.getTime())) return { error: "startsAt must be an ISO-8601 date-time" } as const;
  // a minute of slack lets "start now" through
  if (start.getTime() < now.getTime() - 60_000) return { error: "startsAt is in the past" } as const;
  if (start.getTime() > now.getTime() + EVENT_MAX_AHEAD_DAYS * 86_400_000) return { error: "startsAt is too far ahead" } as const;
  const minutes = raw.durationMinutes;
  if (typeof minutes !== "number" || !Number.isInteger(minutes) || minutes < 15 || minutes > 180) {
    return { error: "durationMinutes must be 15–180" } as const;
  }
  return { title, kind: raw.kind as (typeof EVENT_KINDS)[number], startsAt: start, endsAt: new Date(start.getTime() + minutes * 60_000) } as const;
}

// ---- teleport and interest management ------------------------------------------------------------------------------

export const TELEPORT_GAP_MS = 2000;

/** True when the point lies inside the bounds (on the edge counts). */
export function insideBounds(bounds: Bounds, x: number, z: number) {
  if (bounds.kind === "rect") return Math.abs(x) <= bounds.halfX && Math.abs(z) <= bounds.halfZ;
  return Math.hypot(x, z) <= bounds.r;
}

/** A teleport target made valid: finite, inside the bounds and at least 2 s after the last one; null otherwise. */
export function acceptTeleport(lastAt: number | undefined, target: { x: unknown; z: unknown }, now: number, bounds: Bounds) {
  if (lastAt !== undefined && now - lastAt < TELEPORT_GAP_MS) return null;
  const { x, z } = target;
  if (typeof x !== "number" || typeof z !== "number" || !Number.isFinite(x) || !Number.isFinite(z)) return null;
  return insideBounds(bounds, x, z) ? { x, z } : null;
}

/** A player comes into view within 30 m and leaves it beyond 36 m, so someone at the edge does not flicker. */
export const INTEREST_ADD = 30;
export const INTEREST_DROP = 36;

type Spot = { x: number; z: number };

/** Players bucketed into square cells, so "who is within r metres" looks at a few cells instead of everyone. */
export class SpatialGrid {
  private readonly cells = new Map<string, string[]>();

  constructor(players: ReadonlyMap<string, Spot>, private readonly cell: number) {
    for (const [id, p] of players) {
      const key = this.key(Math.floor(p.x / cell), Math.floor(p.z / cell));
      const bucket = this.cells.get(key);
      if (bucket) bucket.push(id);
      else this.cells.set(key, [id]);
    }
  }

  private key(cx: number, cz: number) {
    return `${cx},${cz}`;
  }

  /** The ids in every cell the circle of radius `r` around the point touches: a superset of those within `r`. */
  near(x: number, z: number, r: number): string[] {
    const out: string[] = [];
    for (let cx = Math.floor((x - r) / this.cell); cx <= Math.floor((x + r) / this.cell); cx++) {
      for (let cz = Math.floor((z - r) / this.cell); cz <= Math.floor((z + r) / this.cell); cz++) {
        const bucket = this.cells.get(this.key(cx, cz));
        if (bucket) out.push(...bucket);
      }
    }
    return out;
  }
}

/**
 * Who a viewer should start and stop seeing, given everyone's position and who it sees now. The viewer always sees
 * itself; ids in `seen` that are no longer in `players` are dropped. A `grid` of `players` (cell size `add` or more)
 * limits the search for newcomers to nearby cells; without one every player is checked.
 */
export function interestDelta(
  viewerId: string,
  players: ReadonlyMap<string, Spot>,
  seen: ReadonlySet<string>,
  add = INTEREST_ADD,
  drop = INTEREST_DROP,
  grid?: SpatialGrid,
) {
  const added: string[] = [];
  const dropped: string[] = [];
  const me = players.get(viewerId);
  for (const id of seen) if (!players.has(id)) dropped.push(id);
  if (!me) return { added, dropped };
  if (!seen.has(viewerId)) added.push(viewerId);
  for (const id of seen) {
    const p = players.get(id);
    if (p && id !== viewerId && Math.hypot(p.x - me.x, p.z - me.z) > drop) dropped.push(id);
  }
  for (const id of grid ? grid.near(me.x, me.z, add) : players.keys()) {
    if (id === viewerId || seen.has(id)) continue;
    const p = players.get(id)!;
    if (Math.hypot(p.x - me.x, p.z - me.z) <= add) added.push(id);
  }
  return { added, dropped };
}
