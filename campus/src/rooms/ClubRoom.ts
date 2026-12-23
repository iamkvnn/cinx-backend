import { matchMaker, type AuthContext, type Client } from "@colyseus/core";
import { verifyToken, type Principal } from "../auth.js";
import { addMember, banUser, findClub, isBanned, isMember, listBans, touchEntered, unbanUser } from "../clubs.js";
import { planOf } from "../features.js";
import { enrolledVideoLessons, videoOf } from "../internal.js";
import { spend } from "../quota.js";
import { refuse } from "./access.js";
import { ActivityRoom, type QuizAllowance } from "./ActivityRoom.js";
import { ClubState } from "./club-schema.js";

/** Users the owner kicked, kept until the club's room closes; a ban is stored instead. */
const removed = new Map<string, Set<string>>();

async function liveRoomOf(clubId: string) {
  const rooms = await matchMaker.query({ name: "club" });
  return rooms.find((r) => (r.metadata as { clubId?: string } | undefined)?.clubId === clubId);
}

/** Where a visitor appears for each template; the layout is the zone's. */
const SPAWNS: Record<string, { x: number; z: number }> = {
  study: { x: 12, z: 18.5 },
  lounge: { x: 0, z: 18 },
  arena: { x: -13, z: 9 },
};

/**
 * A learner's club: the zone layout and its activities, hosted by the club's owner. A public club admits any signed-in
 * user not banned; a private one the owner, its members, or someone with its current code (who becomes a member).
 * Seats are the owner's `campus.club.capacity`; quizzes spend `campus.club.quiz` per UTC day; lectures need
 * `campus.club.lecture` and play lessons of courses the owner is enrolled in. The owner can kick, ban and unban.
 */
export class ClubRoom extends ActivityRoom<ClubState, { clubId: string; title: string }> {
  protected readonly interestManaged = true;
  state = new ClubState();

  /** Refusals carry a stable key (`access.ts`): not-found, banned, removed, private, full. */
  static async onAuth(token: string, options: { clubId?: unknown; code?: unknown }, _context: AuthContext) {
    const who = await verifyToken(token).catch(() => {
      throw refuse("unauthorized");
    });
    if (typeof options?.clubId !== "string") throw refuse("bad-request");
    const c = await findClub(options.clubId);
    if (!c) throw refuse("not-found");
    if (who.userId !== c.ownerId) {
      if (await isBanned(c.id, who.userId)) throw refuse("banned");
      if (removed.get(c.id)?.has(who.userId)) throw refuse("removed");
      if (c.privacy === "private" && !(await isMember(c.id, who.userId))) {
        const code = typeof options.code === "string" ? options.code.trim().toUpperCase() : "";
        if (!c.code || code !== c.code) throw refuse("private");
      }
    }
    const live = await liveRoomOf(c.id);
    if (live && live.clients >= live.maxClients) throw refuse("full");
    return who;
  }

  async onCreate(options: { clubId: string }) {
    const c = await findClub(options.clubId);
    if (!c) throw refuse("not-found");
    if (await liveRoomOf(c.id)) throw refuse("busy");
    const plan = await planOf(c.ownerId);
    if (plan.club.capacity < 1) throw refuse("no-plan");
    this.maxClients = plan.club.capacity;
    Object.assign(this.state, { clubId: c.id, title: c.title, ownerId: c.ownerId, template: c.template, capacity: plan.club.capacity });
    this.resetActivities();
    await this.setMetadata({ clubId: c.id, title: c.title });
    this.setUpWalking();
    this.setUpActivities();

    this.onMessage("kick", (client, msg: { sessionId?: unknown }) => {
      if (!this.isHost(client) || typeof msg.sessionId !== "string") return;
      const target = this.clients.find((c) => c.sessionId === msg.sessionId);
      if (!target || target === client) return;
      const userId = (target.auth as Principal).userId;
      if (!removed.has(this.state.clubId)) removed.set(this.state.clubId, new Set());
      removed.get(this.state.clubId)!.add(userId);
      this.remove(target, "removed");
    });

    this.onMessage("ban", async (client, msg: { userId?: unknown }) => {
      if (!this.isHost(client) || typeof msg.userId !== "string" || msg.userId === this.state.ownerId) return;
      // the name is kept with the ban so the owner's list can show who it is after they left
      const name = this.clients.map((c) => c.auth as Principal).find((p) => p.userId === msg.userId)?.name ?? null;
      await banUser(this.state.clubId, msg.userId, name);
      for (const c of this.clients) {
        if ((c.auth as Principal).userId === msg.userId) this.remove(c, "banned");
      }
      await this.sendBans(client);
    });

    this.onMessage("unban", async (client, msg: { userId?: unknown }) => {
      if (!this.isHost(client) || typeof msg.userId !== "string") return;
      await unbanUser(this.state.clubId, msg.userId);
      removed.get(this.state.clubId)?.delete(msg.userId);
      await this.sendBans(client);
    });

    // the owner's ban list; anyone else gets no answer
    this.onMessage("bans", async (client) => {
      if (this.isHost(client)) await this.sendBans(client);
    });
  }

  onJoin(client: Client, options: { look?: unknown } = {}) {
    super.onJoin(client, options);
    const userId = (client.auth as Principal).userId;
    // a visit (public) or a code (private) makes a member; any entry keeps the club from the idle sweep
    const visit = userId === this.state.ownerId ? touchEntered(this.state.clubId) : Promise.all([addMember(this.state.clubId, userId), touchEntered(this.state.clubId)]);
    visit.catch((err) => console.error("club visit not recorded", err));
  }

  protected placeId() {
    return this.state.clubId;
  }

  protected canModerate(client: Client) {
    return this.isHost(client);
  }

  /** Answers `bans` with the club's ban list, newest first, or `{ ok: false }` when it cannot be read. */
  private async sendBans(client: Client) {
    try {
      client.send("bans", { ok: true, users: await listBans(this.state.clubId) });
    } catch (err) {
      console.error("club bans not read", err);
      client.send("bans", { ok: false });
    }
  }

  protected async spendQuiz(): Promise<QuizAllowance> {
    const owner = await planOf(this.state.ownerId);
    const limit = owner.club.quizPerDay ?? Infinity;
    if (await spend(this.state.ownerId, "campus.club.quiz", limit, new Date(), "day")) return { ok: true, leaderboard: owner.leaderboard };
    return { ok: false, limit: owner.club.quizPerDay };
  }

  protected override readonly buyersOnly = true;

  protected async lectureAllowed() {
    return (await planOf(this.state.ownerId)).club.lecture;
  }

  /** Only a video lesson of a course the owner is enrolled in. */
  protected async lessonVideo(courseId: string, lessonId: string) {
    const enrolled = await enrolledVideoLessons(this.state.ownerId).catch(() => null);
    const course = enrolled?.courses.find((c) => c.courseId === courseId);
    if (!course?.lessons.some((l) => l.lessonId === lessonId)) return { reason: "course" };
    const video = await videoOf(courseId, lessonId).catch(() => null);
    return video?.videoUrl ? { url: video.videoUrl, preview: !!video.preview, courseId, courseTitle: course!.title } : { reason: "video" };
  }

  protected spawn() {
    const at = SPAWNS[this.state.template] ?? SPAWNS.lounge;
    return { x: at.x + (Math.random() - 0.5) * 4, z: at.z, ry: Math.PI };
  }

  protected label() {
    return `club:${this.state.clubId}`;
  }

  onDispose() {
    super.onDispose();
    removed.delete(this.state.clubId);
  }
}
