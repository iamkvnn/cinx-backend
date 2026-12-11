import { randomUUID } from "node:crypto";
import { and, eq, isNull, sql } from "drizzle-orm";
import type { Router } from "express";
import { db } from "../db/client.js";
import { outbox, thread, threadReply } from "../db/schema.js";
import { me, ok, problem } from "../http.js";
import { forbidden, repliesSince, replyOn, tellRoom, threadOn } from "./board.js";
import { hourlyLimitReached, HOUR_MS, postBody, repliedRows, REPLY_BODY_MAX, replyView, type Reply } from "./rules.js";

/** The replies under a thread: create, edit and removal. */
export function commentRoutes(api: Router) {
  api.post("/threads/:id/replies", async (req, res) => {
    const found = await threadOn(req, res, "write");
    if (!found) return;
    const { t } = found;
    if (t.locked) return problem(res, 423, "Locked", "This thread is locked");
    const body = postBody(req.body?.body, REPLY_BODY_MAX);
    if (body === null) return problem(res, 400, "Bad Request", "A reply needs a body of 1–2000 characters");
    const who = me(req);
    const now = new Date();
    if (hourlyLimitReached("reply", await repliesSince(who.userId, new Date(now.getTime() - HOUR_MS)))) {
      return problem(res, 429, "Too Many Requests", "At most 30 replies an hour");
    }
    const row: Reply = { id: randomUUID(), threadId: t.id, authorId: who.userId, authorName: who.name, body, createdAt: now, editedAt: null, deletedAt: null };
    const notices = repliedRows(t, row, now, found.place.title);
    await db.transaction(async (tx) => {
      await tx.insert(threadReply).values(row);
      await tx.update(thread).set({ replyCount: sql`${thread.replyCount} + 1`, lastActivityAt: now }).where(eq(thread.id, t.id));
      if (notices.length) await tx.insert(outbox).values(notices);
    });
    void tellRoom(found.place.kind, found.place.id, "thread:reply", { threadId: t.id, authorName: row.authorName });
    ok(res, "Campus reply created successfully", replyView(row, who.userId), 201);
  });

  api.patch("/replies/:id", async (req, res) => {
    const found = await replyOn(req, res, "write");
    if (!found) return;
    const who = me(req);
    if (found.r.authorId !== who.userId) return forbidden(res, "Only the reply's author can edit it");
    const body = postBody(req.body?.body, REPLY_BODY_MAX);
    if (body === null) return problem(res, 400, "Bad Request", "body must be 1–2000 characters");
    const editedAt = new Date();
    await db.update(threadReply).set({ body, editedAt }).where(eq(threadReply.id, found.r.id));
    ok(res, "Campus reply saved successfully", replyView({ ...found.r, body, editedAt }, who.userId));
  });

  api.delete("/replies/:id", async (req, res) => {
    const found = await replyOn(req, res, "read");
    if (!found) return;
    const mine = found.r.authorId === me(req).userId;
    if (!found.access.host && !(mine && found.access.write)) return forbidden(res, "Only the author or the place's host can remove a reply");
    await db.transaction(async (tx) => {
      const [result] = await tx.update(threadReply).set({ deletedAt: new Date() }).where(and(eq(threadReply.id, found.r.id), isNull(threadReply.deletedAt)));
      if (result.affectedRows === 1) {
        await tx.update(thread).set({ replyCount: sql`greatest(${thread.replyCount} - 1, 0)` }).where(eq(thread.id, found.t.id));
      }
    });
    res.status(204).end();
  });
}
