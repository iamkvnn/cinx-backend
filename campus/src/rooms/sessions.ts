import { CHAT_GAP_MS, sanitizeChat } from "./rules.js";

/** Session rules kept free of Colyseus so they can be tested on their own. A member is a room connection (sessionId). */

export const SESSION_TITLE_MAX = 60;
export const SESSIONS_PER_ROOM = 20;
export const SESSION_PINS_MAX = 5;
export const SESSION_CHAT_MAX = 300;
export const SESSION_CHAT_KEEP = 100;
export const INVITE_TTL_MS = 30_000;

export interface Pin { courseId: string; lessonId: string; title: string; type: string; by: string }
export interface Line { id: number; from: string; name: string; text: string; at: number }

export interface Session {
  id: string;
  /** "" for a private session, which the clients name after the other member. */
  title: string;
  owner: string;
  private: boolean;
  /** In joining order; the first one left becomes owner when the owner leaves. */
  members: string[];
  pins: Pin[];
  chat: Line[];
}

export type Denial = "in-session" | "title" | "limit" | "private-only" | "not-found" | "private" | "not-member" | "not-allowed" | "duplicate" | "busy" | "expired";
type Result<T> = ({ ok: true } & T) | { ok: false; reason: Denial };

const no = (reason: Denial) => ({ ok: false, reason }) as const;

/**
 * The sessions of one room: a group people open and join to study together, with its own voice group, chat and pinned
 * lessons. Public sessions are listed to the room; a private one has two members and starts from an accepted invite.
 * Nothing is stored: a session ends when its last member leaves.
 */
export class Sessions {
  private readonly byId = new Map<string, Session>();
  private readonly ofMember = new Map<string, string>();
  /** Pending invites by `<from>><to>`, with the time each was sent. */
  private readonly invites = new Map<string, number>();
  private readonly lastChat = new Map<string, number>();
  private nextId = 1;
  private nextLine = 1;

  /** `publicAllowed` is false in the Plaza, where only private sessions exist. */
  constructor(private readonly publicAllowed = true) {}

  get(id: string) {
    return this.byId.get(id);
  }

  of(member: string) {
    const id = this.ofMember.get(member);
    return id ? this.byId.get(id) : undefined;
  }

  /** What the whole room sees: the public sessions, oldest first; `studying` is the first pinned lesson's title. */
  list() {
    return [...this.byId.values()].filter((s) => !s.private).map((s) => ({ id: s.id, title: s.title, owner: s.owner, members: s.members.length, studying: s.pins[0]?.title ?? null }));
  }

  open(member: string, rawTitle: unknown): Result<{ session: Session }> {
    if (!this.publicAllowed) return no("private-only");
    if (this.ofMember.has(member)) return no("in-session");
    const title = sanitizeChat(rawTitle, SESSION_TITLE_MAX);
    if (!title) return no("title");
    if (this.list().length >= SESSIONS_PER_ROOM) return no("limit");
    return { ok: true, session: this.create(title, false, [member]) };
  }

  join(member: string, id: unknown): Result<{ session: Session }> {
    if (this.ofMember.has(member)) return no("in-session");
    const session = typeof id === "string" ? this.byId.get(id) : undefined;
    if (!session) return no("not-found");
    if (session.private) return no("private");
    session.members.push(member);
    this.ofMember.set(member, session.id);
    return { ok: true, session };
  }

  /** Takes the member out of its session; the session closes when it was the last one, else the earliest member owns it. */
  leave(member: string): { session: Session; closed: boolean } | null {
    const session = this.of(member);
    this.ofMember.delete(member);
    this.lastChat.delete(member);
    for (const key of this.invites.keys()) if (key.startsWith(`${member}>`) || key.endsWith(`>${member}`)) this.invites.delete(key);
    if (!session) return null;
    session.members = session.members.filter((m) => m !== member);
    if (!session.members.length) {
      this.byId.delete(session.id);
      return { session, closed: true };
    }
    if (session.owner === member) session.owner = session.members[0];
    return { session, closed: false };
  }

  /** The owner or the room's host ends the session for everyone; returns who was in it. */
  close(by: string, id: unknown, host: boolean): Result<{ session: Session; members: string[] }> {
    const session = typeof id === "string" ? this.byId.get(id) : undefined;
    if (!session) return no("not-found");
    // a private session is its two members' business, not the host's
    if (session.owner !== by && !(host && !session.private)) return no("not-allowed");
    const members = [...session.members];
    for (const m of members) {
      this.ofMember.delete(m);
      this.lastChat.delete(m);
    }
    session.members = [];
    this.byId.delete(session.id);
    return { ok: true, session, members };
  }

  /** The owner or the room's host takes someone else out of a public session. */
  remove(by: string, target: unknown, host: boolean): Result<{ session: Session; closed: boolean }> {
    const session = typeof target === "string" ? this.of(target) : undefined;
    if (!session || target === by) return no("not-found");
    if (session.private || (session.owner !== by && !host)) return no("not-allowed");
    return { ok: true, ...this.leave(target as string)! };
  }

  pin(member: string, pin: Omit<Pin, "by">): Result<{ session: Session }> {
    const session = this.of(member);
    if (!session) return no("not-member");
    if (session.pins.some((p) => p.lessonId === pin.lessonId)) return no("duplicate");
    if (session.pins.length >= SESSION_PINS_MAX) return no("limit");
    session.pins.push({ ...pin, by: member });
    return { ok: true, session };
  }

  /** Whoever pinned the lesson, the owner or the room's host takes it down. */
  unpin(member: string, lessonId: unknown, host: boolean): Result<{ session: Session }> {
    const session = this.of(member);
    if (!session) return no("not-member");
    const pin = session.pins.find((p) => p.lessonId === lessonId);
    if (!pin) return no("not-found");
    if (pin.by !== member && session.owner !== member && !host) return no("not-allowed");
    session.pins = session.pins.filter((p) => p !== pin);
    return { ok: true, session };
  }

  /** A chat line for the member's session, or null when it is not in one, spoke too soon or said nothing. */
  say(member: string, name: string, raw: unknown, now: number): { session: Session; line: Line } | null {
    const session = this.of(member);
    if (!session || now - (this.lastChat.get(member) ?? -CHAT_GAP_MS) < CHAT_GAP_MS) return null;
    const text = sanitizeChat(raw, SESSION_CHAT_MAX);
    if (!text) return null;
    this.lastChat.set(member, now);
    const line = { id: this.nextLine++, from: member, name, text, at: now };
    session.chat.push(line);
    if (session.chat.length > SESSION_CHAT_KEEP) session.chat.shift();
    return { session, line };
  }

  /** Asks `to` into a private session; one pending invite per pair, and neither may be in a session. */
  invite(from: string, to: string, now: number): Result<object> {
    if (from === to) return no("not-found");
    if (this.ofMember.has(from)) return no("in-session");
    if (this.ofMember.has(to)) return no("busy");
    const pending = this.invites.get(`${from}>${to}`);
    if (pending !== undefined && now - pending < INVITE_TTL_MS) return no("duplicate");
    this.invites.set(`${from}>${to}`, now);
    return { ok: true };
  }

  /** `to` answers the invite of `from`: accepting within 30 s opens the private session of the two. */
  answer(to: string, from: unknown, accept: boolean, now: number): Result<{ session: Session | null }> {
    const key = `${String(from)}>${to}`;
    const sent = this.invites.get(key);
    if (typeof from !== "string" || sent === undefined) return no("not-found");
    this.invites.delete(key);
    if (!accept) return { ok: true, session: null };
    if (now - sent > INVITE_TTL_MS) return no("expired");
    if (this.ofMember.has(to)) return no("in-session");
    if (this.ofMember.has(from)) return no("busy");
    return { ok: true, session: this.create("", true, [from, to]) };
  }

  private create(title: string, isPrivate: boolean, members: string[]) {
    const session: Session = { id: `s${this.nextId++}`, title, owner: members[0], private: isPrivate, members, pins: [], chat: [] };
    this.byId.set(session.id, session);
    for (const m of members) this.ofMember.set(m, session.id);
    return session;
  }
}
