import { matchMaker, type AuthContext, type Client } from "@colyseus/core";
import { verifyToken, type Principal } from "../auth.js";
import { planOf } from "../features.js";
import { currentEventOf } from "../events.js";
import { coursesOf, holdsCourseOf, instructorIdsOf, videoOf, type InstructorCourse } from "../internal.js";
import { spend } from "../quota.js";
import { findZone } from "../zones.js";
import { refuse } from "./access.js";
import { ActivityRoom, type QuizAllowance } from "./ActivityRoom.js";
import { ownerCourse, qnaAllowed } from "./qna.js";
import { ZoneState } from "./schema.js";

/** Learners the host removed, kept until the zone's room closes. */
const removed = new Map<string, Set<string>>();

async function liveRoomOf(zoneId: string) {
  const rooms = await matchMaker.query({ name: "zone" });
  return rooms.find((r) => (r.metadata as { zoneId?: string } | undefined)?.zoneId === zoneId);
}

/**
 * One instructor's zone. Only the owner and learners holding one of the owner's courses get a seat; the seat count is
 * the owner's `campus.zone.capacity`. One room per zone: a full zone refuses instead of opening a second copy.
 * Activities (`ActivityRoom`) use the owner's `campus.quiz.sessions` and `campus.lecture-hall`, and lessons the owner teaches.
 */
export class ZoneRoom extends ActivityRoom<ZoneState, { zoneId: string; title: string }> {
  protected readonly interestManaged = true;
  state = new ZoneState();
  /** Per user, when their last `qna:asked` was accepted (epoch ms). */
  private readonly lastQna = new Map<string, number>();
  /** The owner's published courses, read from learning at most every five minutes. */
  private courses: { at: number; list: InstructorCourse[] } | null = null;

  /** Refusals carry a stable key (`access.ts`): not-found, removed, no-course, full. */
  static async onAuth(token: string, options: { zoneId?: unknown }, _context: AuthContext) {
    const who = await verifyToken(token).catch(() => {
      throw refuse("unauthorized");
    });
    if (typeof options?.zoneId !== "string") throw refuse("bad-request");
    const z = await findZone(options.zoneId);
    if (!z) throw refuse("not-found");
    if (removed.get(z.id)?.has(who.userId)) throw refuse("removed");
    if (who.userId !== z.ownerId && !(await holdsCourseOf(z.ownerId, who.userId))) throw refuse("no-course");
    const live = await liveRoomOf(z.id);
    if (live && live.clients >= live.maxClients) throw refuse("full");
    return who;
  }

  async onCreate(options: { zoneId: string }) {
    const z = await findZone(options.zoneId);
    if (!z) throw refuse("not-found");
    // two first visitors at once: the second is told to try again, which then joins the first one's room
    if (await liveRoomOf(z.id)) throw refuse("busy");
    const plan = await planOf(z.ownerId);
    if (!plan.host || plan.capacity < 1) throw refuse("no-plan");
    this.maxClients = plan.capacity;
    Object.assign(this.state, { zoneId: z.id, title: z.title, ownerId: z.ownerId, capacity: plan.capacity });
    this.resetActivities();
    await this.setMetadata({ zoneId: z.id, title: z.title });
    this.setUpWalking();
    this.setUpActivities();

    this.onMessage("kick", (client, msg: { sessionId?: unknown }) => {
      if (!this.isHost(client) || typeof msg.sessionId !== "string") return;
      const target = this.clients.find((c) => c.sessionId === msg.sessionId);
      if (!target || target === client) return;
      const userId = (target.auth as Principal).userId;
      if (!removed.has(this.state.zoneId)) removed.set(this.state.zoneId, new Set());
      removed.get(this.state.zoneId)!.add(userId);
      this.remove(target, "removed");
    });

    // a question was posted to learning from the zone: everyone hears who asked about which course, never the question
    this.onMessage("qna:asked", async (client, msg: { courseId?: unknown } | null) => {
      const who = client.auth as Principal;
      const now = Date.now();
      if (!qnaAllowed(this.lastQna.get(who.userId), now)) return;
      // counted before learning answers, so a burst cannot fan out into calls
      this.lastQna.set(who.userId, now);
      const course = ownerCourse(await this.ownerCourses(), msg?.courseId);
      if (course) this.broadcast("qna:asked", { name: who.name, courseTitle: course.title });
    });

    await this.refreshEvent();
    this.clock.setInterval(() => void this.refreshEvent(), 30_000);
  }

  protected placeId() {
    return this.state.zoneId;
  }

  /** The owner's courses; empty when learning cannot be read and nothing is cached. */
  private async ownerCourses() {
    if (this.courses && Date.now() - this.courses.at < 5 * 60_000) return this.courses.list;
    try {
      this.courses = { at: Date.now(), list: await coursesOf(this.state.ownerId, this.state.ownerId) };
    } catch (err) {
      console.warn(`zone ${this.state.zoneId}: courses not read: ${(err as Error)?.message ?? err}`);
    }
    return this.courses?.list ?? [];
  }

  protected canModerate(client: Client) {
    return this.isHost(client);
  }

  protected async spendQuiz(): Promise<QuizAllowance> {
    const owner = await planOf(this.state.ownerId);
    if (await spend(this.state.ownerId, "campus.quiz.sessions", owner.quizSessions)) return { ok: true, leaderboard: owner.leaderboard };
    return { ok: false, limit: Number.isFinite(owner.quizSessions) ? owner.quizSessions : null };
  }

  protected async lectureAllowed() {
    return (await planOf(this.state.ownerId)).lectureHall;
  }

  /** Only a lesson of a course the host teaches. */
  protected async lessonVideo(courseId: string, lessonId: string) {
    const teachers = await instructorIdsOf(courseId).catch(() => [] as string[]);
    if (!teachers.includes(this.state.ownerId)) return { reason: "course" };
    const video = await videoOf(courseId, lessonId).catch(() => null);
    return video?.videoUrl ? { url: video.videoUrl, preview: !!video.preview, courseId, courseTitle: "" } : { reason: "video" };
  }

  /** Shows the zone's live event, or the next one within a day, from the schedule. */
  private async refreshEvent() {
    const e = await currentEventOf(this.state.zoneId).catch(() => null);
    const now = Date.now();
    Object.assign(this.state.event, e
      ? { id: e.id, title: e.title, kind: e.kind, startsAt: e.startsAt.getTime(), endsAt: e.endsAt.getTime(), live: e.startsAt.getTime() <= now, courseTitle: e.courseTitle ?? "" }
      : { id: "", title: "", kind: "", startsAt: 0, endsAt: 0, live: false, courseTitle: "" });
  }

  protected spawn() {
    return { x: (Math.random() - 0.5) * 4, z: 18, ry: Math.PI };
  }

  protected label() {
    return `zone:${this.state.zoneId}`;
  }

  onDispose() {
    super.onDispose();
    removed.delete(this.state.zoneId);
  }
}
