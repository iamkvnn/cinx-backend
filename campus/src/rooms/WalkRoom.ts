import { Room, type Client } from "@colyseus/core";
import { StateView, type MapSchema } from "@colyseus/schema";
import type { Principal } from "../auth.js";
import { courseLearnerIds, instructorIdsOf, lessonOf } from "../internal.js";
import { REPORT_REASONS, saveReport } from "../reports.js";
import { confirmSeasonal, knownUnlocks } from "../seasons.js";
import { acceptStatus, presence, prefOf, savePref, type PresenceActivity, type PresencePlace } from "../presence.js";
import { dropVoice, micTrackOf, setCanPublish, setSubscriptions, voiceEnabled, voiceRoomOf, voiceToken } from "../voice.js";
import { REMOVED_CLOSE, type Removal } from "./access.js";
import { audibleSet, sessionGroup, subscriptionDiff, type Hearer } from "./hearing.js";
import { reportDecision, rosterOf } from "./moderation.js";
import { acceptMove, acceptTeleport, CHAT_GAP_MS, INTEREST_ADD, INTEREST_DROP, interestDelta, LOOK_GAP_MS, EMOTES, sanitizeChat, sanitizeLook, SEAT_REACH, SpatialGrid, withinEarshot, type Bounds, type Seat } from "./rules.js";
import { Player } from "./schema.js";
import { Sessions, type Denial, type Session } from "./sessions.js";

const RECONNECT_SECONDS = 20;
/** How often each client's set of visible players is re-evaluated (4 Hz). */
const INTEREST_MS = 250;
/** How often friends' presence learns where each player stands: a rough place is enough, not every step. */
const PRESENCE_SAMPLE_MS = 5000;

type WalkState = { players: MapSchema<Player>; online: number };

interface ClientRecord {
  lastMove: { x: number; z: number; at: number };
  lastChat?: number;
  lastTeleport?: number;
  /** When it last set its status (`status:set`) and its look (`look:set`). */
  lastStatus?: number;
  lastLook?: number;
  /** The session ids its StateView currently shows; set only in interest-managed rooms. */
  seen?: Set<string>;
  /** Sent out by the host: its dropped socket gets no reconnection window. */
  removing?: boolean;
  /** When its raised hand went up, so the host's roster lists hands in order. */
  handSince?: number;
  /** The users it reported. */
  reported?: Set<string>;
  /** Given a voice token. */
  voiceIn?: boolean;
  /** Connected to LiveKit (`voice:ready`): only then can it be subscribed. */
  voiceReady?: boolean;
  /** The sid of its published microphone, as LiveKit reports it. */
  micTrack?: string;
  /** The speakers it is subscribed to (speaker session -> track sid). */
  hearing?: Map<string, string>;
}

const lookOf = (p: Player) => ({ skin: p.skin, hair: p.hair, hairColor: p.hairColor, top: p.top, bottom: p.bottom, accessory: p.accessory, outfit: p.outfit });

/** The lesson as a session pins it, or null when the user neither holds nor teaches its course. */
async function pinnableLesson(userId: string, courseId: string, lessonId: string) {
  const [teachers, learners] = await Promise.all([instructorIdsOf(courseId), courseLearnerIds(courseId)]);
  if (!teachers.includes(userId) && !learners.includes(userId)) return null;
  const lesson = await lessonOf(courseId, lessonId);
  return { courseId, lessonId, title: lesson.title, type: lesson.lessonType };
}

/**
 * What every campus room shares: avatars that walk at a checked speed inside the room's bounds, chat within earshot,
 * emotes, raised hands, teleports, reports, and a 20 s window to come back after a dropped connection. A room whose state
 * tags `players` with `.view()` sets `interestManaged`, and each client then receives only the players near it.
 */
export abstract class WalkRoom<S extends WalkState, M = unknown> extends Room<{ state: S; metadata: M }> {
  maxMessagesPerSecond = 30;
  /** What the room remembers per connection (session id); created in `onJoin`, dropped whole in `onLeave`. */
  private readonly clientsById = new Map<string, ClientRecord>();
  /** Users the host muted; they stay muted while this room lives. */
  private readonly hostMuted = new Set<string>();
  private voiceSyncing = false;
  private sessions!: Sessions;

  /** True when the state's `players` map is view-tagged, so each client gets a StateView filled by distance. */
  protected readonly interestManaged: boolean = false;

  /** Whether anyone may open a session listed to the room; the Plaza has private sessions only. */
  protected readonly publicSessions: boolean = true;

  protected abstract readonly bounds: Bounds;
  /** Seats an avatar can take with `sit`; none by default. */
  protected readonly seats: Record<string, Seat> = {};
  protected abstract spawn(): { x: number; z: number; ry: number };
  /** How a report names the room, e.g. `plaza#2` or `zone:<id>`. */
  protected abstract label(): string;

  protected setUpWalking() {
    // 15 Hz is enough for walking avatars and halves the traffic of the default 20 Hz
    this.setPatchRate(66);
    if (this.interestManaged) this.clock.setInterval(() => this.refreshViews(), INTEREST_MS);
    this.clock.setInterval(() => this.samplePresence(), PRESENCE_SAMPLE_MS);
    this.setUpVoice();
    this.setUpSessions();

    // the player's status line: on the avatar for the room, in user_pref, and in friends' presence
    // a new look without leaving the room, so the seat, the voice and the session stay
    this.onMessage("look:set", (client, msg: { look?: unknown } | null) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      const now = Date.now();
      if (!player || !rec || now - (rec.lastLook ?? 0) < LOOK_GAP_MS) return;
      rec.lastLook = now;
      const look = sanitizeLook(msg?.look, knownUnlocks(player.userId));
      Object.assign(player, look);
      presence.update(player.userId, this.presenceKey(client.sessionId), { look: lookOf(player) });
      void confirmSeasonal(msg?.look, look, player.userId).then((item) => {
        if (item && this.state.players.get(client.sessionId) === player) player.accessory = item;
      });
    });

    this.onMessage("status:set", (client, msg: { text?: unknown } | null) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!player || !rec) return;
      const now = Date.now();
      const text = acceptStatus(rec.lastStatus, msg?.text, now);
      if (text === null) return;
      rec.lastStatus = now;
      presence.setPref(player.userId, { status: text });
      savePref(player.userId, { status: text }).catch((err) => console.error("campus status not stored", err));
    });

    this.onMessage("move", (client, msg: { x?: unknown; z?: unknown; ry?: unknown; sitting?: unknown }) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!player || !rec) return;
      const now = Date.now();
      const next = acceptMove(rec.lastMove, { x: msg.x, z: msg.z }, now, this.bounds);
      if (!next) return; // a rejected step leaves the avatar where the server last saw it; the client snaps back on the next patch
      // walking off a seat frees it
      if (player.seat && Math.hypot(next.x - player.x, next.z - player.z) > 0.3) {
        player.seat = "";
        player.sitting = false;
      }
      player.x = next.x;
      player.z = next.z;
      if (typeof msg.ry === "number" && Number.isFinite(msg.ry)) player.ry = msg.ry;
      rec.lastMove = { ...next, at: now };
    });

    this.onMessage("chat", (client, msg: { text?: unknown }) => {
      const speaker = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!speaker || !rec) return;
      const now = Date.now();
      if (now - (rec.lastChat ?? 0) < CHAT_GAP_MS) return;
      const text = sanitizeChat(msg.text);
      if (!text) return;
      rec.lastChat = now;
      const line = { from: client.sessionId, name: speaker.name, text };
      for (const other of this.clients) {
        const listener = this.state.players.get(other.sessionId);
        if (listener && withinEarshot(speaker, listener)) other.send("chat", line);
      }
    });

    this.onMessage("emote", (client, msg: { emoji?: unknown }) => {
      if (!(EMOTES as readonly unknown[]).includes(msg.emoji)) return;
      this.broadcast("emote", { from: client.sessionId, emoji: msg.emoji });
    });

    this.onMessage("sit", (client, msg: { seat?: unknown }) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!player || !rec) return;
      if (msg.seat === null || msg.seat === "") {
        player.seat = "";
        player.sitting = false;
        return;
      }
      const seat = typeof msg.seat === "string" ? this.seats[msg.seat] : undefined;
      // the client sat down already: a refusal tells it to stand back up
      const deny = (reason: "unknown" | "reach" | "taken") => client.send("sit:denied", { seat: msg.seat, reason });
      if (!seat) return deny("unknown");
      if (Math.hypot(seat.x - player.x, seat.z - player.z) > SEAT_REACH) return deny("reach");
      for (const other of this.state.players.values()) if (other !== player && other.seat === msg.seat) return deny("taken");
      Object.assign(player, { seat: msg.seat, sitting: true, x: seat.x, z: seat.z, ry: seat.ry });
      rec.lastMove = { x: seat.x, z: seat.z, at: Date.now() };
    });

    this.onMessage("teleport", (client, msg: { x?: unknown; z?: unknown } | null) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!player || !rec) return;
      const now = Date.now();
      const to = acceptTeleport(rec.lastTeleport, { x: msg?.x, z: msg?.z }, now, this.bounds);
      if (!to) {
        client.send("teleport:denied", {});
        return;
      }
      rec.lastTeleport = now;
      Object.assign(player, { x: to.x, z: to.z, sitting: false, seat: "" });
      // the next move is judged from the new spot
      rec.lastMove = { x: to.x, z: to.z, at: now };
      this.refreshView(client);
      presence.update(player.userId, this.presenceKey(client.sessionId), { at: { x: to.x, z: to.z } });
    });

    this.onMessage("hand", (client, msg: { up?: unknown }) => {
      const player = this.state.players.get(client.sessionId);
      const rec = this.clientsById.get(client.sessionId);
      if (!player || !rec) return;
      const up = msg.up === true;
      if (up && !player.hand) rec.handSince = Date.now();
      player.hand = up;
    });

    this.onMessage("report", async (client, msg: { targetId?: unknown; reason?: unknown; note?: unknown }) => {
      const reporter = client.auth as Principal;
      const target = typeof msg.targetId === "string" ? this.state.players.get(msg.targetId) : undefined;
      if (!target || target.userId === reporter.userId || !(REPORT_REASONS as readonly unknown[]).includes(msg.reason)) {
        client.send("report", { ok: false });
        return;
      }
      const rec = this.clientsById.get(client.sessionId);
      if (!rec) return;
      const sent = (rec.reported ??= new Set<string>());
      const decision = reportDecision(sent, target.userId);
      if (decision !== "store") return client.send("report", { ok: decision === "repeat" });
      // counted before the write, so a double click stores one report
      sent.add(target.userId);
      try {
        await saveReport({
          reporterId: reporter.userId,
          targetId: target.userId,
          room: this.label(),
          reason: msg.reason as string,
          note: typeof msg.note === "string" ? msg.note.trim().slice(0, 280) || null : null,
        });
      } catch (err) {
        console.error("report not stored", err);
        sent.delete(target.userId);
        return client.send("report", { ok: false });
      }
      client.send("report", { ok: true });
    });

    // the host's roster: everyone connected, near or not; anyone else gets no answer
    this.onMessage("members", (client) => {
      if (!this.canModerate(client)) return;
      client.send("members", { players: rosterOf(this.state.players, this.handSinceById(), (client.auth as Principal).userId) });
    });
  }

  /**
   * Voice through LiveKit: a token for this room's LiveKit room, the mic state on the avatar, the host's hard mute, and
   * a 4 Hz pass that subscribes each listener to exactly the speakers it may hear (`hearing.ts`).
   */
  private setUpVoice() {
    const room = voiceRoomOf(this.roomId);

    this.onMessage("voice:join", async (client) => {
      const player = this.state.players.get(client.sessionId);
      if (!player) return;
      if (!voiceEnabled()) return client.send("voice:unavailable", {});
      try {
        const muted = this.hostMuted.has(player.userId);
        client.send("voice:token", await voiceToken(room, client.sessionId, { userId: player.userId, name: player.name }, !muted));
        const rec = this.clientsById.get(client.sessionId);
        if (rec) rec.voiceIn = true;
      } catch (err) {
        console.error("campus voice token not made", err);
        client.send("voice:unavailable", {});
      }
    });

    // the client is connected to LiveKit (again): subscriptions set before that are lost, so all are sent anew
    this.onMessage("voice:ready", (client) => {
      const rec = this.clientsById.get(client.sessionId);
      if (!rec?.voiceIn) return;
      rec.voiceReady = true;
      rec.hearing = undefined;
    });

    // the client turned its microphone on or off; the track sid is read from LiveKit, not taken from the client
    this.onMessage("voice:mic", async (client, msg: { on?: unknown } | null) => {
      const player = this.state.players.get(client.sessionId);
      if (!player || !this.clientsById.get(client.sessionId)?.voiceIn || this.hostMuted.has(player.userId)) return;
      const on = msg?.on === true;
      player.mic = on ? "on" : "off";
      if (!on) return;
      try {
        const sid = await micTrackOf(room, client.sessionId);
        const rec = this.clientsById.get(client.sessionId);
        if (sid && rec) rec.micTrack = sid;
      } catch (err) {
        console.error("campus voice track not read", err);
      }
    });

    this.onMessage("voice:mute", (client, msg: { sessionId?: unknown; muted?: unknown } | null) => {
      const target = typeof msg?.sessionId === "string" ? this.state.players.get(msg.sessionId) : undefined;
      if (!this.canModerate(client) || !target || target.userId === (client.auth as Principal).userId) return;
      const muted = msg?.muted !== false;
      if (muted) this.hostMuted.add(target.userId);
      else this.hostMuted.delete(target.userId);
      target.mic = muted ? "muted" : "off";
      const targetRec = this.clientsById.get(msg!.sessionId as string);
      if (muted && targetRec) targetRec.micTrack = undefined;
      if (targetRec?.voiceIn) {
        setCanPublish(room, msg!.sessionId as string, !muted).catch((err) => console.error("campus voice permission not set", err));
      }
    });

    if (voiceEnabled()) this.clock.setInterval(() => void this.syncVoice(room), INTEREST_MS);
  }

  /** The voice group a player is in: its session here; rooms with activities add the quiz and the lecture. */
  protected voiceGroupOf(_sessionId: string, player: Player): string | null {
    return sessionGroup(player.session);
  }

  /**
   * Sessions (`sessions.ts`): anyone opens one, others join, and its members share a voice group, a chat and pinned
   * lessons. The room hears of public sessions through `session:list`; members get `session:state` on every change.
   */
  private setUpSessions() {
    this.sessions = new Sessions(this.publicSessions);
    const deny = (client: Client, reason: Denial) => client.send("session:denied", { reason });

    this.onMessage("session:open", (client, msg: { title?: unknown } | null) => {
      const r = this.sessions.open(client.sessionId, msg?.title);
      if (!r.ok) return deny(client, r.reason);
      this.sessionChanged(r.session, client.sessionId);
    });

    this.onMessage("session:join", (client, msg: { id?: unknown } | null) => {
      const r = this.sessions.join(client.sessionId, msg?.id);
      if (!r.ok) return deny(client, r.reason);
      this.sessionChanged(r.session, client.sessionId);
    });

    this.onMessage("session:leave", (client) => this.leaveSession(client.sessionId, "left"));

    this.onMessage("session:close", (client, msg: { id?: unknown } | null) => {
      const r = this.sessions.close(client.sessionId, msg?.id, this.canModerate(client));
      if (!r.ok) return deny(client, r.reason);
      for (const m of r.members) this.outOfSession(m, "closed");
      this.sendSessionList();
    });

    this.onMessage("session:remove", (client, msg: { sessionId?: unknown } | null) => {
      const r = this.sessions.remove(client.sessionId, msg?.sessionId, this.canModerate(client));
      if (!r.ok) return deny(client, r.reason);
      this.outOfSession(msg!.sessionId as string, "removed");
      this.sessionChanged(r.session);
    });

    // the title and type come from learning, and only someone who holds or teaches the course pins its lesson
    this.onMessage("session:pin", async (client, msg: { courseId?: unknown; lessonId?: unknown } | null) => {
      const { courseId, lessonId } = msg ?? {};
      if (typeof courseId !== "string" || typeof lessonId !== "string" || !this.sessions.of(client.sessionId)) return deny(client, "not-member");
      const userId = (client.auth as Principal).userId;
      const pin = await pinnableLesson(userId, courseId, lessonId).catch(() => null);
      if (!pin) return deny(client, "not-allowed");
      const r = this.sessions.pin(client.sessionId, pin);
      if (!r.ok) return deny(client, r.reason);
      this.sessionChanged(r.session);
    });

    this.onMessage("session:unpin", (client, msg: { lessonId?: unknown } | null) => {
      const r = this.sessions.unpin(client.sessionId, msg?.lessonId, this.canModerate(client));
      if (!r.ok) return deny(client, r.reason);
      this.sessionChanged(r.session);
    });

    this.onMessage("session:chat", (client, msg: { text?: unknown } | null) => {
      const speaker = this.state.players.get(client.sessionId);
      const said = speaker && this.sessions.say(client.sessionId, speaker.name, msg?.text, Date.now());
      if (!said) return;
      for (const c of this.clients) if (said.session.members.includes(c.sessionId)) c.send("session:chat", said.line);
    });

    this.onMessage("session:invite", (client, msg: { sessionId?: unknown } | null) => {
      const from = this.state.players.get(client.sessionId);
      const to = typeof msg?.sessionId === "string" ? this.clients.find((c) => c.sessionId === msg.sessionId) : undefined;
      if (!from || !to) return deny(client, "not-found");
      const r = this.sessions.invite(client.sessionId, to.sessionId, Date.now());
      if (!r.ok) return deny(client, r.reason);
      to.send("session:invited", { from: client.sessionId, userId: from.userId, name: from.name });
    });

    this.onMessage("session:answer", (client, msg: { from?: unknown; accept?: unknown } | null) => {
      const r = this.sessions.answer(client.sessionId, msg?.from, msg?.accept === true, Date.now());
      if (!r.ok) return deny(client, r.reason);
      if (r.session) return this.sessionChanged(r.session, ...r.session.members);
      this.clients.find((c) => c.sessionId === msg!.from)?.send("session:declined", { by: client.sessionId });
    });
  }

  /** True when the connection is in a session the room lists. */
  protected inPublicSession(sessionId: string) {
    const session = this.sessions.of(sessionId);
    return !!session && !session.private;
  }

  private sessionView(s: Session, withChat: boolean) {
    const members = s.members.map((id) => ({ sessionId: id, userId: this.state.players.get(id)?.userId ?? "", name: this.state.players.get(id)?.name ?? "" }));
    return { id: s.id, title: s.title, owner: s.owner, private: s.private, members, pins: s.pins, ...(withChat ? { chat: s.chat } : {}) };
  }

  private sendSessionList(to?: Client) {
    const list = this.sessions.list().map((s) => ({ ...s, ownerName: this.state.players.get(s.owner)?.name ?? "" }));
    if (to) return to.send("session:list", { sessions: list });
    this.broadcast("session:list", { sessions: list });
    // the lobby's zone cards read the count from the room's metadata
    if (this.publicSessions) void this.setMetadata({ ...this.metadata, sessions: list.length } as M).catch(() => undefined);
  }

  /** Tells the members and the room about a session that changed; `joined` just came in and get the chat so far. */
  private sessionChanged(session: Session, ...joined: string[]) {
    for (const c of this.clients) {
      if (!session.members.includes(c.sessionId)) continue;
      const player = this.state.players.get(c.sessionId);
      if (player) player.session = session.id;
      c.send("session:state", this.sessionView(session, joined.includes(c.sessionId)));
    }
    if (!session.private) this.sendSessionList();
  }

  private outOfSession(sessionId: string, why: "left" | "closed" | "removed") {
    const player = this.state.players.get(sessionId);
    if (player) player.session = "";
    this.clients.find((c) => c.sessionId === sessionId)?.send("session:left", { reason: why });
  }

  private leaveSession(sessionId: string, why: "left" | "gone") {
    const left = this.sessions.leave(sessionId);
    if (!left) return;
    if (why === "left") this.outOfSession(sessionId, "left");
    if (left.closed) {
      if (!left.session.private) this.sendSessionList();
      return;
    }
    if (!left.session.private) return this.sessionChanged(left.session);
    // a private session is its two members: it ends when either goes
    const r = this.sessions.close(left.session.owner, left.session.id, false);
    if (r.ok) for (const m of r.members) this.outOfSession(m, "closed");
  }

  /** Brings every listener's subscriptions to what `audibleSet` allows, calling LiveKit only for what changed. */
  private async syncVoice(room: string) {
    if (this.voiceSyncing || ![...this.clientsById.values()].some((r) => r.voiceIn)) return;
    this.voiceSyncing = true;
    try {
      const hearers = new Map<string, Hearer>();
      this.state.players.forEach((p, id) => {
        if (this.clientsById.get(id)?.voiceIn && p.connected) hearers.set(id, { x: p.x, z: p.z, group: this.voiceGroupOf(id, p) });
      });
      // the listeners' LiveKit calls are independent, so they go out together
      await Promise.all([...hearers.keys()].map(async (listener) => {
        const rec = this.clientsById.get(listener);
        if (!rec?.voiceReady) return;
        const want = new Map<string, string>();
        for (const speaker of audibleSet(listener, hearers)) {
          const sid = this.clientsById.get(speaker)?.micTrack;
          if (sid) want.set(speaker, sid);
        }
        const { add, drop } = subscriptionDiff(rec.hearing ?? new Map<string, string>(), want);
        if (!add.length && !drop.length) return;
        try {
          await setSubscriptions(room, listener, add, drop);
          // a listener who left meanwhile has no record to keep
          if (this.clientsById.get(listener) === rec) rec.hearing = want;
        } catch {
          // the listener may not have connected to LiveKit yet; the next pass tries again
        }
      }));
    } finally {
      this.voiceSyncing = false;
    }
  }

  /** Whether the client may read the room's full roster and act on anyone in it: the room's host; nobody in the Plaza. */
  protected canModerate(_client: Client) {
    return false;
  }

  onJoin(client: Client, options: { look?: unknown } = {}) {
    const who = client.auth as Principal;
    const at = this.spawn();
    const player = new Player();
    const look = sanitizeLook(options.look, knownUnlocks(who.userId));
    const mic = this.hostMuted.has(who.userId) ? "muted" : "off";
    Object.assign(player, { userId: who.userId, name: who.name, ...look, ...at, sitting: false, seat: "", hand: false, connected: true, mic, session: "" });
    this.state.players.set(client.sessionId, player);
    this.joinPresence(client.sessionId, player);
    // a seasonal accessory not yet known to be unlocked is put on once the user's unlocks confirm it
    void confirmSeasonal(options.look, look, who.userId).then((item) => {
      if (item && this.state.players.get(client.sessionId) === player) player.accessory = item;
    });
    const rec: ClientRecord = { lastMove: { x: at.x, z: at.z, at: Date.now() } };
    this.clientsById.set(client.sessionId, rec);
    if (this.interestManaged) {
      client.view = new StateView();
      rec.seen = new Set();
      this.refreshView(client);
    }
    this.countOnline();
    this.sendSessionList(client);
  }

  /** Where this room is for friends' presence, read from its state: a club, a zone, else a Plaza channel. */
  protected place(): PresencePlace {
    const s = this.state as unknown as { zoneId?: string; clubId?: string; title?: string; channel?: number };
    if (s.clubId) return { kind: "club", id: s.clubId, title: s.title ?? "", channel: null, roomId: this.roomId };
    if (s.zoneId) return { kind: "zone", id: s.zoneId, title: s.title ?? "", channel: null, roomId: this.roomId };
    return { kind: "plaza", id: this.roomId, title: "", channel: s.channel || null, roomId: this.roomId };
  }

  protected presenceKey(sessionId: string) {
    return `${this.roomId}:${sessionId}`;
  }

  /** Puts a new player in friends' presence (hidden from them until the stored preference is read) and its status on the avatar. */
  private joinPresence(sessionId: string, player: Player) {
    const place = this.place();
    const session = this.presenceKey(sessionId);
    const mine = () => this.state.players.get(sessionId) === player;
    presence.join({
      userId: player.userId, name: player.name, look: lookOf(player), activity: place.kind, since: Date.now(), place,
      at: { x: player.x, z: player.z }, session, push: (status) => { if (mine()) player.status = status; },
    });
    // the user's other tab, if any, lends its status until the stored one is read
    Object.assign(player, { status: presence.get(player.userId)?.status ?? "", activity: place.kind });
    const readPreference = async (attempt = 0): Promise<void> => {
      if (!mine()) return;
      try {
        const pref = await prefOf(player.userId);
        if (!mine()) return;
        player.status = pref.status;
        presence.update(player.userId, session, pref);
      } catch (err) {
        // A transient preference read failure must not leave a visible friend hidden for the whole campus visit.
        // Keep the privacy-safe hidden default until the read succeeds, and retry briefly while this connection lives.
        const retryAfter = [500, 1500][attempt];
        if (mine() && retryAfter !== undefined) {
          setTimeout(() => void readPreference(attempt + 1), retryAfter);
        } else {
          console.error("campus presence settings not read after retries", err);
        }
      }
    };
    void readPreference();
  }

  /** Friends' presence learns each player's spot and look every few seconds instead of on every step. */
  private samplePresence() {
    this.state.players.forEach((p, sessionId) => presence.update(p.userId, this.presenceKey(sessionId), { at: { x: p.x, z: p.z }, look: lookOf(p) }));
  }

  /** Sets the player's activity when it changed, on the avatar and in friends' presence. */
  protected setActivity(sessionId: string, player: Player, activity: PresenceActivity) {
    if (player.activity === activity) return;
    player.activity = activity;
    presence.update(player.userId, this.presenceKey(sessionId), { activity });
  }

  /** Keeps `online` equal to the connected players, which interest management hides from each client. */
  private countOnline() {
    let n = 0;
    for (const p of this.state.players.values()) if (p.connected) n++;
    this.state.online = n;
  }

  /** The raised hands in the order they went up, for the host's roster. */
  private handSinceById() {
    const hands = new Map<string, number>();
    for (const [id, rec] of this.clientsById) if (rec.handSince !== undefined) hands.set(id, rec.handSince);
    return hands;
  }

  /** Refreshes every client's view from one grid of the players, so the pass costs about the neighbours, not everyone. */
  private refreshViews() {
    const grid = new SpatialGrid(this.state.players, INTEREST_ADD);
    this.clients.forEach((c) => this.refreshView(c, grid));
  }

  /** Adds the players that came within range of this client to its view and removes those that walked out of it. */
  protected refreshView(client: Client, grid?: SpatialGrid) {
    const seen = this.clientsById.get(client.sessionId)?.seen;
    if (!seen || !client.view) return;
    const { added, dropped } = interestDelta(client.sessionId, this.state.players, seen, INTEREST_ADD, INTEREST_DROP, grid);
    for (const id of dropped) {
      const player = this.state.players.get(id);
      if (player) client.view.remove(player);
      seen.delete(id);
    }
    for (const id of added) {
      client.view.add(this.state.players.get(id)!);
      seen.add(id);
    }
  }

  /** Sends a client out for good: it sees `REMOVED_CLOSE` with `why` as the reason, and cannot resume the session. */
  protected remove(client: Client, why: Removal) {
    const rec = this.clientsById.get(client.sessionId);
    if (rec) rec.removing = true;
    client.leave(REMOVED_CLOSE, why);
  }

  async onDrop(client: Client) {
    // returning without a reconnection window lets Colyseus call onLeave at once
    if (this.clientsById.get(client.sessionId)?.removing) return;
    const player = this.state.players.get(client.sessionId);
    if (player) player.connected = false;
    this.countOnline();
    await this.allowReconnection(client, RECONNECT_SECONDS);
  }

  onReconnect(client: Client) {
    const player = this.state.players.get(client.sessionId);
    if (!player) return;
    player.connected = true;
    this.countOnline();
    const rec = this.clientsById.get(client.sessionId);
    if (rec) rec.lastMove = { x: player.x, z: player.z, at: Date.now() };
    // what was sent while the connection was down is lost: the list and the player's session are sent again
    this.sendSessionList(client);
    const session = this.sessions.of(client.sessionId);
    if (session) client.send("session:state", this.sessionView(session, true));
    else if (player.session) this.outOfSession(client.sessionId, "closed");
  }

  onLeave(client: Client) {
    this.leaveSession(client.sessionId, "gone");
    presence.leave((client.auth as Principal).userId, this.presenceKey(client.sessionId));
    const rec = this.clientsById.get(client.sessionId);
    this.clientsById.delete(client.sessionId);
    this.state.players.delete(client.sessionId);
    // leaving the campus room ends the voice too, so nobody keeps listening to a room they are no longer in
    if (rec?.voiceIn) void dropVoice(voiceRoomOf(this.roomId), client.sessionId);
    for (const other of this.clientsById.values()) other.hearing?.delete(client.sessionId);
    client.view?.dispose();
    this.countOnline();
  }
}
