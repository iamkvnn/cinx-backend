import { matchMaker } from "@colyseus/core";
import { and, count, eq, gt, isNull } from "drizzle-orm";
import type { Request, Response } from "express";
import { findClub, isBanned, isMember } from "../clubs.js";
import { db } from "../db/client.js";
import { thread, threadReply } from "../db/schema.js";
import { me, problem } from "../http.js";
import { holdsCourseOf } from "../internal.js";
import { findZone } from "../zones.js";
import { type Access, boardAccess, PLACE_KINDS, type PlaceKind } from "./rules.js";

/** Reading a board: the place, the caller's access, the live thread or reply, and the live room's notice. */

export interface Place { kind: PlaceKind; id: string; ownerId: string; privacy: string | null; title: string }

const isPlaceKind = (v: unknown): v is PlaceKind => (PLACE_KINDS as readonly unknown[]).includes(v);

/** The zone, or the club when not archived; null when unknown. */
async function placeOf(kind: string, id: string): Promise<Place | null> {
  if (kind === "zone") {
    const z = await findZone(id);
    return z ? { kind, id: z.id, ownerId: z.ownerId, privacy: null, title: z.title } : null;
  }
  if (kind === "club") {
    const c = await findClub(id);
    return c ? { kind, id: c.id, ownerId: c.ownerId, privacy: c.privacy, title: c.title } : null;
  }
  return null;
}

/** The caller's access to a place's board; asks learning for a zone (a failure there is a 502). */
async function accessTo(place: Place, userId: string): Promise<Access> {
  if (userId === place.ownerId) return boardAccess(place, userId, {});
  if (place.kind === "zone") return boardAccess(place, userId, { holdsCourse: await holdsCourseOf(place.ownerId, userId) });
  const [member, banned] = await Promise.all([isMember(place.id, userId), isBanned(place.id, userId)]);
  return boardAccess(place, userId, { member, banned });
}

async function findThread(id: string) {
  const [row] = await db.select().from(thread).where(and(eq(thread.id, id), isNull(thread.deletedAt))).limit(1);
  return row ?? null;
}

async function findReply(id: string) {
  const [row] = await db.select().from(threadReply).where(and(eq(threadReply.id, id), isNull(threadReply.deletedAt))).limit(1);
  return row ?? null;
}

export async function threadsSince(authorId: string, since: Date) {
  const [row] = await db.select({ n: count() }).from(thread).where(and(eq(thread.authorId, authorId), gt(thread.createdAt, since)));
  return Number(row?.n ?? 0);
}

export async function repliesSince(authorId: string, since: Date) {
  const [row] = await db.select({ n: count() }).from(threadReply).where(and(eq(threadReply.authorId, authorId), gt(threadReply.createdAt, since)));
  return Number(row?.n ?? 0);
}

/** Sends a message to everyone in the place's live room, if one is open; a failure only loses the live notice. */
export async function tellRoom(kind: PlaceKind, placeId: string, type: string, message: unknown) {
  try {
    const key = kind === "zone" ? "zoneId" : "clubId";
    const live = (await matchMaker.query({ name: kind })).find((r) => (r.metadata as Record<string, unknown> | undefined)?.[key] === placeId);
    if (live) await matchMaker.remoteRoomCall(live.roomId, "broadcast", [type, message]);
  } catch (err) {
    console.warn(`board: ${type} not sent to ${kind}:${placeId}: ${(err as Error)?.message ?? err}`);
  }
}

export const notFound = (res: Response, what: string) => problem(res, 404, "Not Found", `${what} not found`);
export const forbidden = (res: Response, detail: string) => problem(res, 403, "Forbidden", detail);

/** The place and the caller's access when it allows `need`; otherwise answers 404 or 403 and returns null. */
export async function board(res: Response, kind: string, placeId: string, userId: string, need: "read" | "write") {
  const place = isPlaceKind(kind) ? await placeOf(kind, placeId) : null;
  if (!place) { notFound(res, "Place"); return null; }
  const access = await accessTo(place, userId);
  if (!access[need]) { forbidden(res, need === "read" ? "You cannot read this board" : "You cannot post on this board"); return null; }
  return { place, access };
}

/** The live thread and its board when the caller has `need` there; otherwise answers and returns null. */
export async function threadOn(req: Request, res: Response, need: "read" | "write") {
  const t = await findThread(String(req.params.id));
  if (!t) { notFound(res, "Thread"); return null; }
  const b = await board(res, t.placeKind, t.placeId, me(req).userId, need);
  return b ? { t, ...b } : null;
}

export async function replyOn(req: Request, res: Response, need: "read" | "write") {
  const r = await findReply(String(req.params.id));
  const t = r ? await findThread(r.threadId) : null;
  if (!r || !t) { notFound(res, "Reply"); return null; }
  const b = await board(res, t.placeKind, t.placeId, me(req).userId, need);
  return b ? { r, t, ...b } : null;
}
