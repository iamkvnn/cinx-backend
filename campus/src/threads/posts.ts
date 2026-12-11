import { randomUUID } from "node:crypto";
import { and, asc, desc, eq, gt, isNull, lt, or } from "drizzle-orm";
import type { Router } from "express";
import { db } from "../db/client.js";
import { thread, threadReply } from "../db/schema.js";
import { me, ok, problem } from "../http.js";
import { board, forbidden, threadOn, threadsSince, tellRoom } from "./board.js";
import {
  boardPage, decodeCursor, hourlyLimitReached, HOUR_MS, pageLimit, postBody, replyPage, replyView, THREAD_BODY_MAX, THREAD_PAGE,
  threadTitle, threadView, REPLY_PAGE, type Thread,
} from "./rules.js";

/** The posts of a board: the thread list, a thread with its replies, and a thread's create, edit and removal. */
export function postRoutes(api: Router) {
  api.get("/places/:kind/:placeId/threads", async (req, res) => {
    const who = me(req);
    const b = await board(res, String(req.params.kind), String(req.params.placeId), who.userId, "read");
    if (!b) return;
    const limit = pageLimit(req.query.limit, THREAD_PAGE);
    const cursor = req.query.cursor === undefined || req.query.cursor === "" ? null : decodeCursor(req.query.cursor);
    if (req.query.cursor && !cursor) return problem(res, 400, "Bad Request", "cursor is not valid");
    const onBoard = and(eq(thread.placeKind, b.place.kind), eq(thread.placeId, b.place.id), isNull(thread.deletedAt));
    const [pinned, rest] = await Promise.all([
      cursor ? Promise.resolve([] as Thread[]) : db.select().from(thread).where(and(onBoard, eq(thread.pinned, true))),
      db.select().from(thread)
        .where(and(onBoard, eq(thread.pinned, false), cursor
          ? or(lt(thread.lastActivityAt, cursor.at), and(eq(thread.lastActivityAt, cursor.at), lt(thread.id, cursor.id)))
          : undefined))
        .orderBy(desc(thread.lastActivityAt), desc(thread.id)).limit(limit + 1),
    ]);
    const page = boardPage(pinned, rest, limit);
    ok(res, "Campus threads fetched successfully", { items: page.items.map((t) => threadView(t, who.userId, true)), nextCursor: page.nextCursor });
  });

  api.post("/places/:kind/:placeId/threads", async (req, res) => {
    const who = me(req);
    const b = await board(res, String(req.params.kind), String(req.params.placeId), who.userId, "write");
    if (!b) return;
    const title = threadTitle(req.body?.title), body = postBody(req.body?.body, THREAD_BODY_MAX);
    if (title === null || body === null) return problem(res, 400, "Bad Request", "A thread needs a title of 1–120 characters and a body of 1–4000");
    const now = new Date();
    if (hourlyLimitReached("thread", await threadsSince(who.userId, new Date(now.getTime() - HOUR_MS)))) {
      return problem(res, 429, "Too Many Requests", "At most 5 threads an hour");
    }
    const row: Thread = {
      id: randomUUID(), placeKind: b.place.kind, placeId: b.place.id, authorId: who.userId, authorName: who.name, title, body,
      pinned: false, locked: false, replyCount: 0, lastActivityAt: now, createdAt: now, editedAt: null, deletedAt: null,
    };
    await db.insert(thread).values(row);
    void tellRoom(b.place.kind, b.place.id, "thread:new", { threadId: row.id, title: row.title, authorName: row.authorName });
    ok(res, "Campus thread created successfully", threadView(row, who.userId, false), 201);
  });

  api.get("/threads/:id", async (req, res) => {
    const found = await threadOn(req, res, "read");
    if (!found) return;
    const limit = pageLimit(req.query.limit, REPLY_PAGE);
    const cursor = req.query.cursor === undefined || req.query.cursor === "" ? null : decodeCursor(req.query.cursor);
    if (req.query.cursor && !cursor) return problem(res, 400, "Bad Request", "cursor is not valid");
    const rows = await db.select().from(threadReply)
      .where(and(eq(threadReply.threadId, found.t.id), isNull(threadReply.deletedAt), cursor
        ? or(gt(threadReply.createdAt, cursor.at), and(eq(threadReply.createdAt, cursor.at), gt(threadReply.id, cursor.id)))
        : undefined))
      .orderBy(asc(threadReply.createdAt), asc(threadReply.id)).limit(limit + 1);
    const page = replyPage(rows, limit);
    const viewer = me(req).userId;
    ok(res, "Campus thread fetched successfully", {
      thread: threadView(found.t, viewer, false), replies: page.items.map((r) => replyView(r, viewer)), nextCursor: page.nextCursor,
    });
  });

  api.patch("/threads/:id", async (req, res) => {
    const found = await threadOn(req, res, "write");
    if (!found) return;
    const who = me(req);
    if (found.t.authorId !== who.userId) return forbidden(res, "Only the thread's author can edit it");
    const changes: Partial<Thread> = {};
    if (req.body?.title !== undefined) {
      const title = threadTitle(req.body.title);
      if (title === null) return problem(res, 400, "Bad Request", "title must be 1–120 characters");
      changes.title = title;
    }
    if (req.body?.body !== undefined) {
      const body = postBody(req.body.body, THREAD_BODY_MAX);
      if (body === null) return problem(res, 400, "Bad Request", "body must be 1–4000 characters");
      changes.body = body;
    }
    if (!Object.keys(changes).length) return problem(res, 400, "Bad Request", "Nothing to change: send title or body");
    changes.editedAt = new Date();
    await db.update(thread).set(changes).where(eq(thread.id, found.t.id));
    ok(res, "Campus thread saved successfully", threadView({ ...found.t, ...changes }, who.userId, false));
  });

  // soft delete: the thread and its replies disappear from the board, the rows stay for reports
  api.delete("/threads/:id", async (req, res) => {
    const found = await threadOn(req, res, "read");
    if (!found) return;
    const mine = found.t.authorId === me(req).userId;
    if (!found.access.host && !(mine && found.access.write)) return forbidden(res, "Only the author or the place's host can remove a thread");
    await db.update(thread).set({ deletedAt: new Date() }).where(and(eq(thread.id, found.t.id), isNull(thread.deletedAt)));
    res.status(204).end();
  });
}
