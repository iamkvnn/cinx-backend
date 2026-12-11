import { and, eq } from "drizzle-orm";
import type { Request, Response, Router } from "express";
import { db } from "../db/client.js";
import { thread, userReport } from "../db/schema.js";
import { me, ok, problem } from "../http.js";
import { REPORT_REASONS, saveReport } from "../reports.js";
import { forbidden, type Place, replyOn, threadOn } from "./board.js";
import { chars, REPORT_NOTE_MAX, threadView, type Thread } from "./rules.js";

/** Stores a report on a post unless the caller already reported it; never on one's own post. */
async function report(req: Request, res: Response, place: Place, refKind: "thread" | "reply", refId: string, authorId: string) {
  const who = me(req);
  const reason = req.body?.reason, note = req.body?.note;
  if (!(REPORT_REASONS as readonly unknown[]).includes(reason)) return problem(res, 400, "Bad Request", `reason must be one of ${REPORT_REASONS.join(", ")}`);
  if (note !== undefined && note !== null && (typeof note !== "string" || chars(note.trim()) > REPORT_NOTE_MAX)) {
    return problem(res, 400, "Bad Request", "note must be text of at most 280 characters");
  }
  if (authorId === who.userId) return problem(res, 400, "Bad Request", "You cannot report your own post");
  const [already] = await db.select({ id: userReport.id }).from(userReport)
    .where(and(eq(userReport.reporterId, who.userId), eq(userReport.refKind, refKind), eq(userReport.refId, refId))).limit(1);
  if (!already) {
    await saveReport({
      reporterId: who.userId, targetId: authorId, room: `${place.kind}:${place.id}`, reason: reason as string,
      note: typeof note === "string" ? note.trim() || null : null, refKind, refId,
    });
  }
  res.status(204).end();
}

/** What the host and the readers do about a post: pin or lock a thread, report a thread or a reply. */
export function moderationRoutes(api: Router) {
  api.patch("/threads/:id/moderation", async (req, res) => {
    const found = await threadOn(req, res, "read");
    if (!found) return;
    if (!found.access.host) return forbidden(res, "Only the place's host can pin or lock a thread");
    const changes: Partial<Thread> = {};
    for (const key of ["pinned", "locked"] as const) {
      const v = req.body?.[key];
      if (v === undefined) continue;
      if (typeof v !== "boolean") return problem(res, 400, "Bad Request", `${key} must be true or false`);
      changes[key] = v;
    }
    if (!Object.keys(changes).length) return problem(res, 400, "Bad Request", "Nothing to change: send pinned or locked");
    await db.update(thread).set(changes).where(eq(thread.id, found.t.id));
    ok(res, "Campus thread moderated successfully", threadView({ ...found.t, ...changes }, me(req).userId, false));
  });

  api.post("/threads/:id/report", async (req, res) => {
    const found = await threadOn(req, res, "read");
    if (!found) return;
    await report(req, res, found.place, "thread", found.t.id, found.t.authorId);
  });

  api.post("/replies/:id/report", async (req, res) => {
    const found = await replyOn(req, res, "read");
    if (!found) return;
    await report(req, res, found.place, "reply", found.r.id, found.r.authorId);
  });
}
