import { randomUUID } from "node:crypto";
import { maskWords } from "../clubs.js";
import type { thread, threadReply } from "../db/schema.js";

/** Board rules with no I/O: limits, validation, paging, access and the shapes sent to clients. */

export type Thread = typeof thread.$inferSelect;
export type Reply = typeof threadReply.$inferSelect;
export const PLACE_KINDS = ["zone", "club"] as const;
export type PlaceKind = (typeof PLACE_KINDS)[number];

export const THREAD_TITLE_MAX = 120;
export const THREAD_BODY_MAX = 4000;
export const REPLY_BODY_MAX = 2000;
/** A thread's body in a list is cut to this many characters. */
export const LIST_BODY_MAX = 280;
export const REPORT_NOTE_MAX = 280;
export const THREADS_PER_HOUR = 5;
export const REPLIES_PER_HOUR = 30;
export const THREAD_PAGE = { fallback: 20, max: 50 } as const;
export const REPLY_PAGE = { fallback: 30, max: 100 } as const;
export const HOUR_MS = 3_600_000;

// ---- pure rules -----------------------------------------------------------------------------------------------------

export const chars = (text: string) => [...text].length;

/** A thread's title: whitespace collapsed, 1–120 characters, blocked words masked; null when unusable. */
export function threadTitle(raw: unknown) {
  if (typeof raw !== "string") return null;
  const text = raw.replace(/\s+/g, " ").trim();
  if (!text || chars(text) > THREAD_TITLE_MAX) return null;
  return maskWords(text);
}

/** A post's body: line breaks kept (at most one blank line in a row), 1–`max` characters, blocked words masked. */
export function postBody(raw: unknown, max: number) {
  if (typeof raw !== "string") return null;
  const text = raw.replace(/\r\n?/g, "\n").replace(/[^\S\n]+/g, " ").replace(/ ?\n ?/g, "\n").replace(/\n{3,}/g, "\n\n").trim();
  if (!text || chars(text) > max) return null;
  return text.split("\n").map(maskWords).join("\n");
}

/** The first `max` characters, without splitting a surrogate pair. */
export function cut(text: string, max: number) {
  return chars(text) <= max ? text : [...text].slice(0, max).join("");
}

/** A page size from the query: the fallback when missing or not a positive integer, never above `max`. */
export function pageLimit(raw: unknown, page: { fallback: number; max: number }) {
  const n = typeof raw === "string" && raw.trim() ? Number(raw) : NaN;
  return Number.isInteger(n) && n >= 1 ? Math.min(n, page.max) : page.fallback;
}

export interface Cursor { at: Date; id: string }

/** An opaque cursor: the last item's sort time (epoch ms) and id. */
export function encodeCursor(c: Cursor) {
  return Buffer.from(`${c.at.getTime()}:${c.id}`, "utf8").toString("base64url");
}

/** The cursor, or null when it is not one this service wrote. */
export function decodeCursor(raw: unknown): Cursor | null {
  if (typeof raw !== "string" || !raw || raw.length > 200) return null;
  const text = Buffer.from(raw, "base64url").toString("utf8");
  const sep = text.indexOf(":");
  if (sep < 1) return null;
  const ms = Number(text.slice(0, sep));
  const id = text.slice(sep + 1);
  if (!Number.isSafeInteger(ms) || ms < 0 || !/^[\w-]{1,36}$/.test(id)) return null;
  return { at: new Date(ms), id };
}

/** Newest activity first; the id breaks ties so a cursor never skips or repeats a thread. */
export function byActivity(a: Pick<Thread, "lastActivityAt" | "id">, b: Pick<Thread, "lastActivityAt" | "id">) {
  return b.lastActivityAt.getTime() - a.lastActivityAt.getTime() || (a.id < b.id ? 1 : a.id > b.id ? -1 : 0);
}

/**
 * One page of a board: on the first page every pinned thread, then up to `limit` others by latest activity. `rest` is
 * fetched with one extra row, which only says whether a next page exists.
 */
export function boardPage(pinned: Thread[], rest: Thread[], limit: number) {
  const items = rest.slice(0, limit);
  const last = items.at(-1);
  return {
    items: [...[...pinned].sort(byActivity), ...items],
    nextCursor: rest.length > limit && last ? encodeCursor({ at: last.lastActivityAt, id: last.id }) : null,
  };
}

/** One page of replies, oldest first; `rows` holds one extra row when a next page exists. */
export function replyPage(rows: Reply[], limit: number) {
  const items = rows.slice(0, limit);
  const last = items.at(-1);
  return { items, nextCursor: rows.length > limit && last ? encodeCursor({ at: last.createdAt, id: last.id }) : null };
}

export interface Access { read: boolean; write: boolean; host: boolean }
const NO_ACCESS: Access = { read: false, write: false, host: false };

/**
 * Who may read and write a board. The place's owner is its host. A zone: whoever may enter it (a holder of one of the
 * owner's courses). A club: read when public or a member, write when a member; a banned user neither.
 */
export function boardAccess(
  place: { kind: PlaceKind; ownerId: string; privacy: string | null }, userId: string,
  facts: { holdsCourse?: boolean; member?: boolean; banned?: boolean },
): Access {
  if (userId === place.ownerId) return { read: true, write: true, host: true };
  if (place.kind === "zone") return facts.holdsCourse ? { read: true, write: true, host: false } : NO_ACCESS;
  if (facts.banned) return NO_ACCESS;
  return { read: !!facts.member || place.privacy === "public", write: !!facts.member, host: false };
}

/** Whether `recent` posts in the last hour already reach the hourly limit for this kind of post. */
export function hourlyLimitReached(kind: "thread" | "reply", recent: number) {
  return recent >= (kind === "thread" ? THREADS_PER_HOUR : REPLIES_PER_HOUR);
}

/** A club pin as a pinned thread: a link's host or the note's first 60 characters, then text and URL (as `drizzle/0010`). */
export function pinAsThread(pin: { kind: string; text: string; url: string | null }) {
  let host = "";
  if (pin.kind === "link" && pin.url) {
    try {
      host = new URL(pin.url).host;
    } catch {
      host = "";
    }
  }
  return { title: cut(host || cut(pin.text, 60).trim(), THREAD_TITLE_MAX), body: [pin.text, pin.url].filter(Boolean).join("\n") };
}

/**
 * The `campus.thread.replied` v1 outbox row to the thread's author; none when the author replied to themselves.
 * `placeTitle` is the zone's or club's title at the time, left out when unknown.
 */
export function repliedRows(
  t: Pick<Thread, "id" | "placeKind" | "placeId" | "title" | "authorId">, reply: Pick<Reply, "id" | "authorId" | "authorName">, now: Date,
  placeTitle?: string | null,
) {
  if (t.authorId === reply.authorId) return [];
  return [{
    id: randomUUID(),
    eventType: "CampusThreadReplied",
    eventVersion: 1,
    routingKey: "campus.thread.replied",
    aggregateType: "CampusThread",
    aggregateId: t.id,
    payload: {
      threadId: t.id, replyId: reply.id, placeKind: t.placeKind, placeId: t.placeId, title: t.title,
      ...(placeTitle ? { placeTitle } : {}),
      replierId: reply.authorId, replierName: reply.authorName, recipientIds: [t.authorId], occurredAt: now.toISOString(),
    },
    occurredAt: now,
    status: "PENDING",
    attempts: 0,
    nextAttemptAt: now,
  }];
}

export function threadView(t: Thread, viewerId: string, inList: boolean) {
  return {
    id: t.id, placeKind: t.placeKind, placeId: t.placeId, authorId: t.authorId, authorName: t.authorName, title: t.title,
    body: inList ? cut(t.body, LIST_BODY_MAX) : t.body, pinned: t.pinned, locked: t.locked, replyCount: t.replyCount,
    lastActivityAt: t.lastActivityAt.toISOString(), createdAt: t.createdAt.toISOString(),
    editedAt: t.editedAt?.toISOString() ?? null, mine: t.authorId === viewerId,
  };
}

export function replyView(r: Reply, viewerId: string) {
  return {
    id: r.id, threadId: r.threadId, authorId: r.authorId, authorName: r.authorName, body: r.body,
    createdAt: r.createdAt.toISOString(), editedAt: r.editedAt?.toISOString() ?? null, mine: r.authorId === viewerId,
  };
}
