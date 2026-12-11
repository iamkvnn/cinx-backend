import { eq } from "drizzle-orm";
import { db } from "./db/client.js";
import { userPref } from "./db/schema.js";
import type { Refusal } from "./rooms/access.js";
import { sanitizeChat } from "./rooms/rules.js";

/**
 * Who is on the campus right now, for friends: an in-memory index of every connected player (where, doing what, their
 * status line), kept by the rooms, plus the stored status and "hidden" preference (`user_pref`). One process holds all
 * the rooms, so the index is the whole campus; a second process would need a shared store.
 */

export const STATUS_MAX = 60;
/** One `status:set` per connection this often. */
export const STATUS_GAP_MS = 5000;

export type PlaceKind = "plaza" | "zone" | "club";
export type PresenceActivity = PlaceKind | "quiz" | "lecture" | "session";

export interface PresencePlace {
  kind: PlaceKind;
  /** The zone's or club's id; the room id for a Plaza channel. */
  id: string;
  /** The zone's or club's title; "" for the Plaza, which the client names. */
  title: string;
  channel: number | null;
  roomId: string;
}

export interface PresenceEntry {
  userId: string;
  name: string;
  look: Record<string, string>;
  status: string;
  hidden: boolean;
  activity: PresenceActivity;
  /** When the user entered this place (epoch ms). */
  since: number;
  place: PresencePlace;
  /** In the room's coordinates, sampled every few seconds and on a teleport. */
  at: { x: number; z: number };
  /** The connection (`<roomId>:<sessionId>`); only it updates or removes the entry. */
  session: string;
  /** Puts a status changed elsewhere (the API, another tab) on the live avatar. */
  push?: (status: string) => void;
}

/** A status line as stored: whitespace collapsed, blocked words masked; "" clears it, null when not a string or too long. */
export function statusText(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const text = raw.replace(/\s+/g, " ").trim();
  if ([...text].length > STATUS_MAX) return null;
  return text ? (sanitizeChat(text) ?? "") : "";
}

/** The status a `status:set` sets, or null when it came too soon after the last one or is not a valid line. */
export function acceptStatus(lastAt: number | undefined, raw: unknown, now: number) {
  if (lastAt !== undefined && now - lastAt < STATUS_GAP_MS) return null;
  return statusText(raw);
}

/** What a player's activity is derived from, read from the room once a second. */
export interface ActivityFacts {
  place: PlaceKind;
  /** The seat taken (`lecture:r:c`, `study:t:n`), "" when standing. */
  seat: string;
  host: boolean;
  /** A quiz game is in a question or its reveal. */
  quiz: boolean;
  /** The player answered in the current game or stands on an answer pad. */
  playing: boolean;
  lectureLive: boolean;
  /** The player is in a public session; a private one is nobody's business. */
  session: boolean;
}

/** The activity friends see: playing (or hosting) a quiz, at a live lecture, in a public session, else the place. */
export function activityOf(f: ActivityFacts): PresenceActivity {
  if (f.place === "plaza") return "plaza";
  if (f.quiz && (f.playing || f.host)) return "quiz";
  if (f.lectureLive && (f.seat.startsWith("lecture:") || f.host)) return "lecture";
  return f.session ? "session" : f.place;
}

/** What decides whether the viewer could follow a friend in, by the rules the room's door applies. */
export type JoinFacts =
  | { kind: "plaza"; full: boolean }
  | { kind: "zone"; found: boolean; owner: boolean; holdsCourse: boolean; full: boolean }
  | { kind: "club"; found: boolean; owner: boolean; banned: boolean; private: boolean; member: boolean; full: boolean };

/** `canJoin` and the refusal key (`access.ts`) the room's `onAuth` would give, in its order. */
export function joinDecision(f: JoinFacts): { canJoin: boolean; reason: Refusal | null } {
  const no = (reason: Refusal) => ({ canJoin: false, reason });
  if (f.kind === "zone") {
    if (!f.found) return no("not-found");
    if (!f.owner && !f.holdsCourse) return no("no-course");
  }
  if (f.kind === "club") {
    if (!f.found) return no("not-found");
    if (!f.owner && f.banned) return no("banned");
    if (!f.owner && f.private && !f.member) return no("private");
  }
  if (f.full) return no("full");
  return { canJoin: true, reason: null };
}

/** Every connected player by user; a user in two tabs has two entries and the newest one counts. */
export class PresenceIndex {
  private readonly byUser = new Map<string, PresenceEntry[]>();

  /** Adds a connection; until its preference is read it carries the user's other connection's, else hidden. */
  join(entry: Omit<PresenceEntry, "status" | "hidden">) {
    const list = this.byUser.get(entry.userId) ?? [];
    const prev = list.at(-1);
    list.push({ ...entry, status: prev?.status ?? "", hidden: prev?.hidden ?? true });
    this.byUser.set(entry.userId, list);
  }

  update(userId: string, session: string, patch: Partial<Pick<PresenceEntry, "activity" | "at" | "look" | "status" | "hidden">>) {
    const e = this.byUser.get(userId)?.find((x) => x.session === session);
    if (e) Object.assign(e, patch);
  }

  /** A changed preference reaches every connection of the user and their avatars. */
  setPref(userId: string, pref: { status?: string; hidden?: boolean }) {
    for (const e of this.byUser.get(userId) ?? []) {
      if (pref.hidden !== undefined) e.hidden = pref.hidden;
      if (pref.status !== undefined) {
        e.status = pref.status;
        e.push?.(pref.status);
      }
    }
  }

  leave(userId: string, session: string) {
    const list = this.byUser.get(userId)?.filter((x) => x.session !== session) ?? [];
    if (list.length) this.byUser.set(userId, list);
    else this.byUser.delete(userId);
  }

  /** The user's newest connection, or undefined when they are not on the campus. */
  get(userId: string) {
    return this.byUser.get(userId)?.at(-1);
  }

  get size() {
    return this.byUser.size;
  }
}

export const presence = new PresenceIndex();

export async function prefOf(userId: string) {
  const [row] = await db.select().from(userPref).where(eq(userPref.userId, userId)).limit(1);
  return { status: row?.statusText ?? "", hidden: row?.hidden ?? false };
}

/** Stores the given fields of the user's preference, creating the row on the first change. */
export async function savePref(userId: string, pref: { status?: string; hidden?: boolean }, now = new Date()) {
  const set = {
    ...(pref.status !== undefined ? { statusText: pref.status } : {}),
    ...(pref.hidden !== undefined ? { hidden: pref.hidden } : {}),
    updatedAt: now,
  };
  await db.insert(userPref).values({ userId, statusText: pref.status ?? "", hidden: pref.hidden ?? false, updatedAt: now }).onDuplicateKeyUpdate({ set });
}
