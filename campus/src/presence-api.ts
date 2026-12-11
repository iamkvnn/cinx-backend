import { matchMaker } from "@colyseus/core";
import express from "express";
import { ok, problem, type Authed, type Middleware } from "./http.js";
import { findClub, isBanned, isMember } from "./clubs.js";
import { friendIdsOf, holdsCourseOf } from "./internal.js";
import { joinDecision, presence, prefOf, savePref, statusText, type JoinFacts, type PresenceEntry } from "./presence.js";
import { findZone } from "./zones.js";


const CACHE_MS = 60_000;
const CACHE_MAX = 5000;

/** A per-key cache of successful reads for a minute; a failure is never cached. */
function cached<T>(read: (key: string) => Promise<T>) {
  const hits = new Map<string, { value: T; until: number }>();
  return async (key: string) => {
    const now = Date.now();
    const hit = hits.get(key);
    if (hit && hit.until > now) return hit.value;
    const value = await read(key);
    if (hits.size >= CACHE_MAX) for (const [k, v] of hits) if (v.until <= now) hits.delete(k);
    hits.set(key, { value, until: now + CACHE_MS });
    return value;
  };
}

const friendsOf = cached(friendIdsOf);
// keyed `<ownerId> <userId>`: the same course check the zone's door makes, asked once a minute per pair
const holdsCourse = cached((key) => {
  const [ownerId, userId] = key.split(" ");
  return holdsCourseOf(ownerId, userId);
});

/** What the viewer's door check for the friend's place would say; a dependency that cannot be read counts as a refusal. */
async function joinFacts(e: PresenceEntry, viewerId: string, full: boolean): Promise<JoinFacts> {
  const { kind, id } = e.place;
  if (kind === "plaza") return { kind, full };
  if (kind === "zone") {
    const z = await findZone(id);
    const owner = z?.ownerId === viewerId;
    const holds = !z || owner ? false : await holdsCourse(`${z.ownerId} ${viewerId}`).catch(() => false);
    return { kind, found: !!z, owner, holdsCourse: holds, full };
  }
  const c = await findClub(id);
  const owner = c?.ownerId === viewerId;
  const [banned, member] = c && !owner ? await Promise.all([isBanned(c.id, viewerId), isMember(c.id, viewerId)]) : [false, false];
  return { kind, found: !!c, owner, banned, private: c?.privacy === "private", member, full };
}

/** `GET/PUT /me/presence` and `GET /friends/online`; `authenticate` sets the principal. */
export function presenceApi(authenticate: Middleware) {
  const api = express.Router();

  api.get("/me/presence", authenticate, async (req, res) => {
    ok(res, "Campus presence settings fetched successfully", await prefOf((req as Authed).principal.userId));
  });

  api.put("/me/presence", authenticate, async (req, res) => {
    const body = (req.body ?? {}) as { status?: unknown; hidden?: unknown };
    const status = body.status === undefined ? undefined : statusText(body.status);
    if (status === null) return problem(res, 400, "Bad Request", "status must be text of at most 60 characters");
    if (body.hidden !== undefined && typeof body.hidden !== "boolean") return problem(res, 400, "Bad Request", "hidden must be a boolean");
    const hidden = body.hidden as boolean | undefined;
    if (status === undefined && hidden === undefined) return problem(res, 400, "Bad Request", "status or hidden is required");
    const userId = (req as Authed).principal.userId;
    await savePref(userId, { status, hidden });
    presence.setPref(userId, { status, hidden });
    res.status(204).end();
  });

  // friends on the campus now, where and doing what, and whether the viewer could follow them in
  api.get("/friends/online", authenticate, async (req, res) => {
    const viewerId = (req as Authed).principal.userId;
    let ids: string[];
    try {
      ids = await friendsOf(viewerId);
    } catch (err) {
      console.warn(`campus friends of ${viewerId} could not be read: ${(err as Error)?.message ?? err}`);
      return problem(res, 502, "Bad Gateway", "The friends list could not be read");
    }
    const online = ids.map((id) => presence.get(id)).filter((e): e is PresenceEntry => !!e && !e.hidden);
    if (!online.length) return ok(res, "Online friends fetched successfully", []);
    const rooms = await matchMaker.findRoomsByIds([...new Set(online.map((e) => e.place.roomId))]);
    const items = await Promise.all(online.map(async (e) => {
      const room = rooms.get(e.place.roomId);
      const { canJoin, reason } = joinDecision(await joinFacts(e, viewerId, !!room && room.clients >= room.maxClients));
      return {
        userId: e.userId, name: e.name, look: e.look, status: e.status, activity: e.activity,
        since: new Date(e.since).toISOString(), place: e.place, at: { x: Math.round(e.at.x * 10) / 10, z: Math.round(e.at.z * 10) / 10 },
        canJoin, reason,
      };
    }));
    items.sort((a, b) => Number(b.canJoin) - Number(a.canJoin) || a.name.localeCompare(b.name, "vi"));
    ok(res, "Online friends fetched successfully", items);
  });

  return api;
}
