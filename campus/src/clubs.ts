import { matchMaker } from "@colyseus/core";
import { randomInt, randomUUID } from "node:crypto";
import { and, count, desc, eq, inArray, isNull, lt, or } from "drizzle-orm";
import express, { type Request, type Response } from "express";
import type { Principal } from "./auth.js";
import { db } from "./db/client.js";
import { club, clubBan, clubMember } from "./db/schema.js";
import { planOf } from "./features.js";
import { me, ok, problem } from "./http.js";
import { enrolledVideoLessons } from "./internal.js";
import { usedThisPeriod } from "./quota.js";
import { CHAT_MAX, sanitizeChat } from "./rooms/rules.js";

/** Learner clubs: their rows, the `/clubs` API and the daily sweep that archives idle ones. */

export type Club = typeof club.$inferSelect;
export const CLUB_TEMPLATES = ["study", "lounge", "arena"] as const;
export const CLUB_PRIVACY = ["public", "private"] as const;
export const TITLE_MAX = 48;
export const SUBTITLE_MAX = 120;
export const IDLE_DAYS = 60;
const LIST_LIMIT = 100;
const BAN_LIST_LIMIT = 200;
// no 0/O or 1/I: a code is read aloud and typed by hand
const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

// ---- pure rules -----------------------------------------------------------------------------------------------------

/** Masks the chat filter's blocked words word by word, so a text longer than a chat line is filtered too. */
export function maskWords(text: string) {
  return text.split(" ").map((w) => (w && w.length <= CHAT_MAX ? sanitizeChat(w) ?? w : w)).join(" ");
}

/** A title or subtitle with its whitespace collapsed; null when missing but required, too long, or holding a filtered word. */
export function clubText(raw: unknown, max: number, required: boolean) {
  if (raw !== undefined && raw !== null && typeof raw !== "string") return null;
  const text = (raw ?? "").replace(/\s+/g, " ").trim();
  if ((required && !text) || [...text].length > max) return null;
  return maskWords(text) === text ? text : null;
}

export function newCode() {
  return Array.from({ length: 8 }, () => CODE_ALPHABET[randomInt(CODE_ALPHABET.length)]).join("");
}

/** Who may enter: nobody banned; the owner, anyone for a public club, members for a private one. */
export function mayEnter(c: Pick<Club, "ownerId" | "privacy">, userId: string, member: boolean, banned: boolean) {
  if (userId === c.ownerId) return true;
  return !banned && (c.privacy === "public" || member);
}

// ---- data access ----------------------------------------------------------------------------------------------------

export async function findClub(id: string) {
  const [row] = await db.select().from(club).where(and(eq(club.id, id), isNull(club.archivedAt))).limit(1);
  return row ?? null;
}

async function clubByCode(code: string) {
  const [row] = await db.select().from(club).where(and(eq(club.code, code), isNull(club.archivedAt))).limit(1);
  return row ?? null;
}

async function ownedClubs(ownerId: string) {
  return db.select().from(club).where(and(eq(club.ownerId, ownerId), isNull(club.archivedAt))).orderBy(desc(club.createdAt));
}

/** Public clubs, the caller's own and the private ones they are a member of, newest first. */
async function visibleClubs(userId: string) {
  const memberOf = db.select({ id: clubMember.clubId }).from(clubMember).where(eq(clubMember.userId, userId));
  return db.select().from(club)
    .where(and(isNull(club.archivedAt), or(eq(club.privacy, "public"), eq(club.ownerId, userId), inArray(club.id, memberOf))))
    .orderBy(desc(club.createdAt)).limit(LIST_LIMIT);
}

export async function isMember(clubId: string, userId: string) {
  const [row] = await db.select({ userId: clubMember.userId }).from(clubMember)
    .where(and(eq(clubMember.clubId, clubId), eq(clubMember.userId, userId))).limit(1);
  return !!row;
}

export async function isBanned(clubId: string, userId: string) {
  const [row] = await db.select({ userId: clubBan.userId }).from(clubBan)
    .where(and(eq(clubBan.clubId, clubId), eq(clubBan.userId, userId))).limit(1);
  return !!row;
}

export async function addMember(clubId: string, userId: string, now = new Date()) {
  await db.insert(clubMember).ignore().values({ clubId, userId, joinedAt: now });
}

/** Someone entered the club's room: the idle sweep counts from here. */
export async function touchEntered(clubId: string, now = new Date()) {
  await db.update(club).set({ lastEnteredAt: now }).where(eq(club.id, clubId));
}

export async function banUser(clubId: string, userId: string, name: string | null, now = new Date()) {
  await db.insert(clubBan).ignore().values({ clubId, userId, userName: name, bannedAt: now });
}

/** The club's bans as the owner's list shows them, newest first; `name` is "" when the ban kept none. */
export async function listBans(clubId: string) {
  const rows = await db.select().from(clubBan).where(eq(clubBan.clubId, clubId)).orderBy(desc(clubBan.bannedAt)).limit(BAN_LIST_LIMIT);
  return rows.map(banView);
}

export const banView = (b: Pick<typeof clubBan.$inferSelect, "userId" | "userName" | "bannedAt">) =>
  ({ userId: b.userId, name: b.userName ?? "", bannedAt: b.bannedAt.toISOString() });

export async function unbanUser(clubId: string, userId: string) {
  await db.delete(clubBan).where(and(eq(clubBan.clubId, clubId), eq(clubBan.userId, userId)));
}

/** Archives clubs nobody entered for 60 days; returns how many. */
export async function archiveIdleClubs(now = new Date()) {
  const [result] = await db.update(club).set({ archivedAt: now, code: null, updatedAt: now })
    .where(and(isNull(club.archivedAt), lt(club.lastEnteredAt, new Date(now.getTime() - IDLE_DAYS * 86_400_000))));
  return result.affectedRows;
}

let sweep: ReturnType<typeof setInterval> | null = null;

async function runSweep() {
  try {
    const n = await archiveIdleClubs();
    if (n) console.log(`club sweep: archived ${n} idle club(s)`);
  } catch (err) {
    console.warn(`club sweep: ${(err as Error)?.message ?? err}`);
  }
}

/** Runs the idle-club sweep now and then once a day; every instance may run it, the update is idempotent. */
export function startClubSweep() {
  if (sweep) return;
  void runSweep();
  sweep = setInterval(() => void runSweep(), 86_400_000);
}

export function stopClubSweep() {
  if (sweep) clearInterval(sweep);
  sweep = null;
}

// ---- views ----------------------------------------------------------------------------------------------------------

async function onlineByClub() {
  const rooms = await matchMaker.query({ name: "club" });
  const online = new Map<string, number>();
  for (const r of rooms) {
    const id = (r.metadata as { clubId?: string } | undefined)?.clubId;
    if (id) online.set(id, r.clients);
  }
  return online;
}

async function clubViews(rows: Club[], viewer: Principal) {
  if (!rows.length) return [];
  const ids = rows.map((c) => c.id);
  const owners = [...new Set(rows.map((c) => c.ownerId))];
  const [online, members, mine, banned, plans] = await Promise.all([
    onlineByClub(),
    db.select({ clubId: clubMember.clubId, n: count() }).from(clubMember).where(inArray(clubMember.clubId, ids)).groupBy(clubMember.clubId),
    db.select({ clubId: clubMember.clubId }).from(clubMember).where(and(eq(clubMember.userId, viewer.userId), inArray(clubMember.clubId, ids))),
    db.select({ clubId: clubBan.clubId }).from(clubBan).where(and(eq(clubBan.userId, viewer.userId), inArray(clubBan.clubId, ids))),
    // one owner's plan failing leaves their clubs at capacity 0 instead of failing the list
    Promise.all(owners.map((o) => planOf(o).then((p) => [o, p.club.capacity] as const).catch(() => [o, 0] as const))),
  ]);
  const memberCount = new Map(members.map((m) => [m.clubId, Number(m.n)]));
  const memberOf = new Set(mine.map((m) => m.clubId));
  const bannedFrom = new Set(banned.map((b) => b.clubId));
  const capacity = new Map(plans);
  return rows.map((c) => ({
    id: c.id, title: c.title, subtitle: c.subtitle, ownerId: c.ownerId, ownerName: c.ownerName,
    privacy: c.privacy, template: c.template,
    capacity: capacity.get(c.ownerId) ?? 0,
    online: online.get(c.id) ?? 0,
    members: memberCount.get(c.id) ?? 0,
    canEnter: mayEnter(c, viewer.userId, memberOf.has(c.id), bannedFrom.has(c.id)),
    mine: c.ownerId === viewer.userId,
    createdAt: c.createdAt.toISOString(),
  }));
}

async function clubView(c: Club, viewer: Principal) {
  return (await clubViews([c], viewer))[0];
}

// ---- API ------------------------------------------------------------------------------------------------------------


/** The `/clubs` routes; mounted behind the campus API's bearer check, which sets the principal. */
export function clubsApi() {
  const api = express.Router();

  /** The club when it exists and the caller owns it; otherwise answers 404 or 403 and returns null. */
  async function owned(req: Request, res: Response) {
    const c = await findClub(String(req.params.id));
    if (!c) { problem(res, 404, "Not Found", "Club not found"); return null; }
    if (c.ownerId !== me(req).userId) { problem(res, 403, "Forbidden", "Only the club's owner can do this"); return null; }
    return c;
  }

  api.get("/", async (req, res) => {
    ok(res, "Campus clubs fetched successfully", await clubViews(await visibleClubs(me(req).userId), me(req)));
  });

  api.get("/mine", async (req, res) => {
    const who = me(req);
    const [rows, plan, quizToday] = await Promise.all([ownedClubs(who.userId), planOf(who.userId), usedThisPeriod(who.userId, "campus.club.quiz", new Date(), "day")]);
    // only the owner reads the invite code of a private club, here
    const views = await clubViews(rows, who);
    const codes = new Map(rows.map((c) => [c.id, c.code]));
    const clubs = views.map((v) => (v.privacy === "private" ? { ...v, inviteCode: codes.get(v.id) ?? null } : v));
    ok(res, "Campus clubs fetched successfully", { clubs, plan: plan.club, usage: { quizToday } });
  });

  api.post("/", async (req, res) => {
    const who = me(req);
    const title = clubText(req.body?.title, TITLE_MAX, true);
    const subtitle = clubText(req.body?.subtitle, SUBTITLE_MAX, false);
    if (title === null || subtitle === null) return problem(res, 422, "Unprocessable Entity", "The club's name or subtitle is empty, too long or not allowed", "club-name");
    const template = req.body?.template, privacy = req.body?.privacy;
    if (!(CLUB_TEMPLATES as readonly unknown[]).includes(template) || !(CLUB_PRIVACY as readonly unknown[]).includes(privacy)) {
      return problem(res, 422, "Unprocessable Entity", "template must be study, lounge or arena and privacy public or private");
    }
    const [plan, owned] = await Promise.all([planOf(who.userId), ownedClubs(who.userId)]);
    if (owned.length >= plan.club.create) return problem(res, 403, "Forbidden", "The plan's club limit is reached", "club-limit");
    if (privacy === "private" && !plan.club.private) return problem(res, 403, "Forbidden", "The current plan does not include private clubs", "club-private");
    const now = new Date();
    const row: Club = {
      id: randomUUID(), ownerId: who.userId, ownerName: who.name, title, subtitle, template, privacy,
      code: privacy === "private" ? newCode() : null, lastEnteredAt: now, archivedAt: null, createdAt: now, updatedAt: now,
    };
    await db.insert(club).values(row);
    ok(res, "Campus club created successfully", await clubView(row, who));
  });

  api.post("/join", async (req, res) => {
    const who = me(req);
    const code = typeof req.body?.code === "string" ? req.body.code.trim().toUpperCase() : "";
    const c = code ? await clubByCode(code) : null;
    if (!c) return problem(res, 404, "Not Found", "No club has this code", "club-code");
    if (c.ownerId !== who.userId) {
      if (await isBanned(c.id, who.userId)) return problem(res, 403, "Forbidden", "You are banned from this club", "club-banned");
      await addMember(c.id, who.userId);
    }
    ok(res, "Campus club joined successfully", await clubView(c, who));
  });

  api.patch("/:id", async (req, res) => {
    const c = await owned(req, res);
    if (!c) return;
    const body = req.body ?? {};
    const changes: Partial<Club> = {};
    if (body.title !== undefined) {
      const title = clubText(body.title, TITLE_MAX, true);
      if (title === null) return problem(res, 422, "Unprocessable Entity", "The club's name is empty, too long or not allowed", "club-name");
      changes.title = title;
    }
    if (body.subtitle !== undefined) {
      const subtitle = clubText(body.subtitle, SUBTITLE_MAX, false);
      if (subtitle === null) return problem(res, 422, "Unprocessable Entity", "The club's subtitle is too long or not allowed", "club-name");
      changes.subtitle = subtitle;
    }
    if (body.template !== undefined) {
      if (!(CLUB_TEMPLATES as readonly unknown[]).includes(body.template)) return problem(res, 422, "Unprocessable Entity", "template must be study, lounge or arena");
      changes.template = body.template;
    }
    if (body.privacy !== undefined && body.privacy !== c.privacy) {
      if (!(CLUB_PRIVACY as readonly unknown[]).includes(body.privacy)) return problem(res, 422, "Unprocessable Entity", "privacy must be public or private");
      if (body.privacy === "private" && !(await planOf(c.ownerId)).club.private) {
        return problem(res, 403, "Forbidden", "The current plan does not include private clubs", "club-private");
      }
      changes.privacy = body.privacy;
      changes.code = body.privacy === "private" ? newCode() : null;
    }
    const next = { ...c, ...changes, updatedAt: new Date() };
    await db.update(club).set({ ...changes, updatedAt: next.updatedAt }).where(eq(club.id, c.id));
    ok(res, "Campus club saved successfully", await clubView(next, me(req)));
  });

  // archiving keeps the rows; an open room keeps running until it empties, but nobody new gets in
  api.delete("/:id", async (req, res) => {
    const c = await owned(req, res);
    if (!c) return;
    const now = new Date();
    await db.update(club).set({ archivedAt: now, code: null, updatedAt: now }).where(eq(club.id, c.id));
    res.status(204).end();
  });

  api.post("/:id/code", async (req, res) => {
    const c = await owned(req, res);
    if (!c) return;
    if (c.privacy !== "private") return problem(res, 409, "Conflict", "A public club has no code");
    const code = newCode();
    await db.update(club).set({ code, updatedAt: new Date() }).where(eq(club.id, c.id));
    ok(res, "Campus club code renewed successfully", { code });
  });

  api.get("/:id/lessons", async (req, res) => {
    const c = await owned(req, res);
    if (!c) return;
    if (!(await planOf(c.ownerId)).club.lecture) return problem(res, 403, "Forbidden", "The current plan does not include club lectures");
    ok(res, "Campus club lessons fetched successfully", await enrolledVideoLessons(c.ownerId));
  });

  return api;
}
