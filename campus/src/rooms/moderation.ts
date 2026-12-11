import type { Player } from "./schema.js";

/** At most this many people one connection may report; a flood stops here instead of filling `user_report`. */
export const REPORTS_PER_SESSION = 10;

/** One person in the room as the host's roster lists them. */
export interface RosterEntry {
  sessionId: string;
  userId: string;
  name: string;
  /** The avatar's top colour: the person's colour on the map and in lists. */
  color: string;
  /** The seat id taken (`lecture:r:c`, `study:t:n`), or "" when standing. */
  seat: string;
  hand: boolean;
  /** When the hand went up (epoch ms); null while it is down. */
  handAt: number | null;
  /** The room's host, who asked for the roster. */
  host: boolean;
  /** The microphone: `off`, `on`, or `muted` by the host. */
  mic: string;
}

type RosterSource = Pick<Player, "userId" | "name" | "top" | "seat" | "hand" | "connected"> & { mic?: string };

/**
 * Everyone connected to the room, the host included: raised hands first, in the order they went up, then by name.
 * Someone in the reconnection window is left out until they are back.
 */
export function rosterOf(players: ReadonlyMap<string, RosterSource>, handSince: ReadonlyMap<string, number>, hostId: string): RosterEntry[] {
  const out: RosterEntry[] = [];
  for (const [sessionId, p] of players) {
    if (!p.connected) continue;
    const handAt = p.hand ? (handSince.get(sessionId) ?? 0) : null;
    out.push({ sessionId, userId: p.userId, name: p.name, color: p.top, seat: p.seat, hand: p.hand, handAt, host: p.userId === hostId, mic: p.mic || "off" });
  }
  return out.sort((a, b) => {
    if (a.handAt !== null || b.handAt !== null) {
      if (a.handAt === null) return 1;
      if (b.handAt === null) return -1;
      if (a.handAt !== b.handAt) return a.handAt - b.handAt;
    }
    return a.name.localeCompare(b.name, "vi");
  });
}

/**
 * Whether a report is stored: once per reporter and target while the reporter stays connected, and at most
 * `REPORTS_PER_SESSION` people per connection. `repeat` means it was already stored, so the reporter still hears "sent".
 */
export function reportDecision(sent: ReadonlySet<string>, targetUserId: string): "store" | "repeat" | "limit" {
  if (sent.has(targetUserId)) return "repeat";
  return sent.size >= REPORTS_PER_SESSION ? "limit" : "store";
}
