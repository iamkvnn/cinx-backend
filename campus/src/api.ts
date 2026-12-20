import { matchMaker } from "@colyseus/core";
import express, { type NextFunction, type Request, type Response } from "express";
import { verifyToken, type Principal } from "./auth.js";
import { ok, problem, type Authed } from "./http.js";
import { clubsApi } from "./clubs.js";
import { planOf } from "./features.js";
import { presenceApi } from "./presence-api.js";
import { avgQuizPlayers } from "./activity.js";
import { courseLearnerIds, coursesOf, holdsCourseOf, learnerCountOf, learnerIdsOf, taughtVideoLessons } from "./internal.js";
import { cancelEvent, findEvent, insertEvent, updateEvent, remindedAmong, removeReminder, setReminder, upcomingEvents } from "./events.js";
import { spend, usedThisPeriod } from "./quota.js";
import { currentSeason, seasonView, unlocksOf } from "./seasons.js";
import { validateEvent } from "./rooms/rules.js";
import { threadsApi } from "./threads/routes.js";
import { findZone, listZones, saveZone, zoneOf, type Zone } from "./zones.js";

/** The campus HTTP API under `/api/v1/campus`. Successes use the cinx `ApiResponse` shape, failures `ProblemDetail`. */

async function authenticate(req: Request, res: Response, next: NextFunction) {
  const header = req.headers.authorization ?? "";
  try {
    (req as Authed).principal = await verifyToken(header.startsWith("Bearer ") ? header.slice(7) : undefined);
    next();
  } catch {
    problem(res, 401, "Unauthorized", "A valid bearer token is required");
  }
}

const finite = (n: number) => (Number.isFinite(n) ? n : null);

/** Who is in the zone's room now and how many public sessions it holds; zeros when the room is not up. */
async function liveIn(zoneId: string) {
  const rooms = await matchMaker.query({ name: "zone" });
  const room = rooms.find((r) => (r.metadata as { zoneId?: string } | undefined)?.zoneId === zoneId);
  return { online: room?.clients ?? 0, sessions: (room?.metadata as { sessions?: number } | undefined)?.sessions ?? 0 };
}

async function zoneView(z: Zone, viewer: Principal) {
  const [plan, live, canEnter] = await Promise.all([
    // an owner whose plan cannot be read shows a closed zone rather than failing the whole list
    planOf(z.ownerId).catch(() => null),
    liveIn(z.id),
    viewer.userId === z.ownerId ? Promise.resolve(true) : holdsCourseOf(z.ownerId, viewer.userId).catch(() => false),
  ]);
  return {
    id: z.id, title: z.title, subtitle: z.subtitle, ownerId: z.ownerId, ownerName: z.ownerName,
    capacity: plan?.capacity ?? 0, online: live.online, sessions: live.sessions, open: !!plan && plan.host && plan.capacity > 0, canEnter,
  };
}

function cleanText(v: unknown, max: number) {
  return typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, max) : "";
}

export function campusApi() {
  const api = express.Router();
  api.use(express.json({ limit: "16kb" }));

  // how many are in each Plaza channel, for the lobby before joining; `roomId` joins that channel
  api.get("/presence", async (_req, res) => {
    const rooms = await matchMaker.query({ name: "plaza" });
    ok(res, "Campus presence fetched successfully", {
      plaza: rooms
        .map((r) => ({ channel: (r.metadata as { channel?: number } | undefined)?.channel ?? 0, roomId: r.roomId, online: r.clients, capacity: r.maxClients }))
        .sort((a, b) => a.channel - b.channel),
    });
  });

  api.get("/zones", authenticate, async (req, res) => {
    const viewer = (req as Authed).principal;
    const zones = await Promise.all((await listZones()).map((z) => zoneView(z, viewer)));
    ok(res, "Campus zones fetched successfully", zones);
  });

  api.get("/zones/mine", authenticate, async (req, res) => {
    const me = (req as Authed).principal;
    const [z, plan, quizSessions, eventsScheduled] = await Promise.all([
      zoneOf(me.userId), planOf(me.userId),
      usedThisPeriod(me.userId, "campus.quiz.sessions"), usedThisPeriod(me.userId, "campus.events.scheduled"),
    ]);
    // a stat that cannot be read (learning down) is left out rather than failing the page
    const [learners, avgPlayers] = z
      ? await Promise.all([learnerCountOf(me.userId).catch(() => null), avgQuizPlayers(z.id).catch(() => null)])
      : [null, null];
    ok(res, "Campus zone fetched successfully", {
      zone: z ? await zoneView(z, me) : null,
      plan: { ...plan, quizSessions: finite(plan.quizSessions), eventsScheduled: finite(plan.eventsScheduled) },
      // spent this UTC month, for the Studio's meters
      usage: { quizSessions, eventsScheduled },
      stats: learners !== null && avgPlayers !== null ? { learners, quizGames: quizSessions, avgPlayers } : null,
      canHost: me.roles.includes("INSTRUCTOR") && plan.host,
    });
  });

  api.put("/zones/mine", authenticate, async (req, res) => {
    const me = (req as Authed).principal;
    if (!me.roles.includes("INSTRUCTOR")) return problem(res, 403, "Forbidden", "Only instructors host a zone");
    const plan = await planOf(me.userId);
    if (!plan.host) return problem(res, 403, "Forbidden", "The current plan does not include a campus zone");
    const title = cleanText(req.body?.title, 60);
    const subtitle = cleanText(req.body?.subtitle, 120);
    if (!title) return problem(res, 400, "Bad Request", "title is required");
    const z = await saveZone(me, { title, subtitle });
    ok(res, "Campus zone saved successfully", await zoneView(z, me));
  });

  // the lessons a zone host can lecture from: video lessons of the courses they teach
  api.get("/zones/mine/lessons", authenticate, async (req, res) => {
    const me = (req as Authed).principal;
    if (!me.roles.includes("INSTRUCTOR")) return problem(res, 403, "Forbidden", "Only instructors host a zone");
    try {
      ok(res, "Campus zone lessons fetched successfully", await taughtVideoLessons(me.userId));
    } catch {
      problem(res, 502, "Bad Gateway", "The lessons could not be read");
    }
  });

  api.get("/zones/:id", authenticate, async (req, res) => {
    const z = await findZone(String(req.params.id));
    if (!z) return problem(res, 404, "Not Found", "Zone not found");
    ok(res, "Campus zone fetched successfully", await zoneView(z, (req as Authed).principal));
  });

  // the zone owner's published courses, with whether the viewer holds each (the board's and Q&A's course picker)
  api.get("/zones/:id/courses", authenticate, async (req, res) => {
    const z = await findZone(String(req.params.id));
    if (!z) return problem(res, 404, "Not Found", "Zone not found");
    try {
      ok(res, "Campus zone courses fetched successfully", await coursesOf(z.ownerId, (req as Authed).principal.userId));
    } catch {
      problem(res, 502, "Bad Gateway", "The courses could not be read");
    }
  });

  // upcoming events of every zone, with whether the caller may enter each and rang its bell
  api.get("/events", authenticate, async (req, res) => {
    const viewer = (req as Authed).principal;
    const events = await upcomingEvents();
    const reminded = await remindedAmong(viewer.userId, events.map((e) => e.id));
    const zones = new Map<string, Awaited<ReturnType<typeof zoneView>> | null>();
    for (const e of events) {
      if (!zones.has(e.zoneId)) {
        const z = await findZone(e.zoneId);
        zones.set(e.zoneId, z ? await zoneView(z, viewer) : null);
      }
    }
    const now = Date.now();
    ok(res, "Campus events fetched successfully", events.filter((e) => zones.get(e.zoneId)).map((e) => {
      const z = zones.get(e.zoneId)!;
      return {
        id: e.id, title: e.title, kind: e.kind, startsAt: e.startsAt.toISOString(), endsAt: e.endsAt.toISOString(),
        live: e.startsAt.getTime() <= now, zoneId: z.id, zoneTitle: z.title, ownerName: z.ownerName, canEnter: z.canEnter,
        reminded: reminded.has(e.id), courseId: e.courseId, courseTitle: e.courseTitle,
      };
    }));
  });

  api.post("/events", authenticate, async (req, res) => {
    const me = (req as Authed).principal;
    const z = await zoneOf(me.userId);
    if (!z) return problem(res, 403, "Forbidden", "Create your zone before scheduling events");
    const input = validateEvent(req.body ?? {}, new Date());
    if ("error" in input) return problem(res, 400, "Bad Request", String(input.error));
    // an event about one of the owner's courses goes to that course's learners only
    const courseId = req.body?.courseId;
    if (courseId !== undefined && courseId !== null && (typeof courseId !== "string" || !courseId)) {
      return problem(res, 400, "Bad Request", "courseId must be one of your courses");
    }
    const course = typeof courseId === "string" ? (await coursesOf(me.userId, me.userId)).find((c) => c.courseId === courseId) : undefined;
    if (typeof courseId === "string" && !course) return problem(res, 400, "Bad Request", "courseId must be one of your courses");
    const plan = await planOf(me.userId);
    if (!(await spend(me.userId, "campus.events.scheduled", plan.eventsScheduled))) {
      return problem(res, 403, "Forbidden", "The plan's scheduled events for this month are used up");
    }
    // learning down must not lose the event: it is scheduled, only nobody is told
    const learners = await (course ? courseLearnerIds(course.courseId) : learnerIdsOf(me.userId)).catch((err) => {
      console.warn(`campus event: learners of ${me.userId} could not be read, no notice sent: ${(err as Error)?.message ?? err}`);
      return [] as string[];
    });
    const e = await insertEvent({
      zoneId: z.id, ownerId: me.userId, title: input.title, kind: input.kind, startsAt: input.startsAt, endsAt: input.endsAt,
      courseId: course?.courseId ?? null, courseTitle: course ? course.title.slice(0, 255) : null,
    }, z.title, learners);
    ok(res, "Campus event scheduled successfully", {
      id: e.id, title: e.title, kind: e.kind, startsAt: e.startsAt.toISOString(), endsAt: e.endsAt.toISOString(),
      courseId: e.courseId, courseTitle: e.courseTitle,
    });
  });

  // an event that has started is not edited: its audience is already in the room
  api.put("/events/:id", authenticate, async (req, res) => {
    const e = await findEvent(String(req.params.id));
    if (!e || e.ownerId !== (req as Authed).principal.userId || e.status !== "SCHEDULED") return problem(res, 404, "Not Found", "Event not found");
    const now = new Date();
    if (e.startsAt.getTime() <= now.getTime()) return problem(res, 409, "Conflict", "An event that has started cannot be edited");
    const input = validateEvent(req.body ?? {}, now);
    if ("error" in input) return problem(res, 400, "Bad Request", String(input.error));
    const zoneTitle = (await findZone(e.zoneId))?.title ?? "";
    if (!(await updateEvent(e, { title: input.title, kind: input.kind, startsAt: input.startsAt, endsAt: input.endsAt }, zoneTitle))) return problem(res, 404, "Not Found", "Event not found");
    ok(res, "Campus event updated successfully", { id: e.id, title: input.title, kind: input.kind, startsAt: input.startsAt.toISOString(), endsAt: input.endsAt.toISOString() });
  });

  // cancelling does not give the use back: the learners were already told
  api.delete("/events/:id", authenticate, async (req, res) => {
    const e = await findEvent(String(req.params.id));
    if (!e || e.ownerId !== (req as Authed).principal.userId) return problem(res, 404, "Not Found", "Event not found");
    await cancelEvent(e, (await findZone(e.zoneId))?.title ?? "");
    ok(res, "Campus event cancelled successfully", null);
  });

  // the caller's bell on an event: a reminder 15 minutes before it starts, and word if it is cancelled
  api.put("/events/:id/reminder", authenticate, async (req, res) => {
    const result = await setReminder(String(req.params.id), (req as Authed).principal.userId);
    if (result === "not-found") return problem(res, 404, "Not Found", "Event not found");
    if (result === "closed") return problem(res, 409, "Conflict", "The event has started or its reminder has gone out");
    res.status(204).end();
  });

  api.delete("/events/:id/reminder", authenticate, async (req, res) => {
    await removeReminder(String(req.params.id), (req as Authed).principal.userId);
    res.status(204).end();
  });

  // the season in force (or null) and every seasonal accessory the caller has unlocked, in any season
  api.get("/seasons/current", authenticate, async (req, res) => {
    const [s, unlocked] = await Promise.all([currentSeason(), unlocksOf((req as Authed).principal.userId)]);
    ok(res, "Campus season fetched successfully", { season: s ? seasonView(s, req.headers["accept-language"]) : null, unlocked: [...unlocked] });
  });

  api.use("/clubs", authenticate, clubsApi());
  // the viewer's status and visibility, and which friends are on the campus
  api.use(presenceApi(authenticate));
  // the community board of zones and clubs
  api.use(threadsApi(authenticate));

  api.use((err: unknown, _req: Request, res: Response, _next: NextFunction) => {
    console.error(err);
    problem(res, 502, "Bad Gateway", "A dependency of the campus did not answer");
  });
  return api;
}
