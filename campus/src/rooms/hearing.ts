import { EARSHOT } from "./rules.js";

/** What hearing needs to know of a player: where it stands and the voice group it is in, if any. */
export interface Hearer { x: number; z: number; group: string | null }

/**
 * The voice group a player is in: the quiz it plays, the lecture it attends or its session, in that order; null when
 * it just walks. The host joins the quiz while one runs, else the live lecture.
 */
export function voiceGroup(p: { seat: string; host: boolean; playing: boolean; quiz: boolean; lectureLive: boolean; session: string }): string | null {
  if (p.quiz && (p.playing || p.host)) return "quiz";
  if (p.lectureLive && (p.seat.startsWith("lecture:") || p.host)) return "lecture";
  return sessionGroup(p.session);
}

/** The voice group of a session id; null for "". */
export const sessionGroup = (session: string) => (session ? `session:${session}` : null);

/**
 * Who `listener` hears: everyone in its group, wherever they stand; with no group, everyone within earshot who is not
 * in a group either. A group is closed both ways, so it is not overheard by someone walking past.
 */
export function audibleSet(listenerId: string, players: ReadonlyMap<string, Hearer>): Set<string> {
  const me = players.get(listenerId);
  const out = new Set<string>();
  if (!me) return out;
  for (const [id, p] of players) {
    if (id === listenerId) continue;
    if (me.group !== null ? p.group === me.group : p.group === null && Math.hypot(p.x - me.x, p.z - me.z) <= EARSHOT) out.add(id);
  }
  return out;
}

/** The track sids to subscribe and to drop, going from the speakers `had` (speaker → sid) to those `want` now. */
export function subscriptionDiff(had: ReadonlyMap<string, string>, want: ReadonlyMap<string, string>) {
  const add: string[] = [];
  const drop: string[] = [];
  for (const [speaker, sid] of want) if (had.get(speaker) !== sid) add.push(sid);
  for (const [speaker, sid] of had) if (want.get(speaker) !== sid) drop.push(sid);
  return { add, drop };
}
