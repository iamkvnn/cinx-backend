import assert from "node:assert/strict";
import { test } from "node:test";
import { acceptStatus, activityOf, joinDecision, PresenceIndex, STATUS_GAP_MS, statusText, type ActivityFacts, type PresenceEntry } from "../src/presence.ts";

const facts = (extra: Partial<ActivityFacts> = {}): ActivityFacts =>
  ({ place: "zone", seat: "", host: false, quiz: false, playing: false, lectureLive: false, session: false, ...extra });

test("a status line is trimmed, filtered and capped at 60 characters; empty clears it", () => {
  assert.equal(statusText("  Đang   ôn thi  "), "Đang ôn thi");
  assert.equal(statusText(""), "");
  assert.equal(statusText("   "), "");
  assert.equal(statusText("ẩ".repeat(60)), "ẩ".repeat(60));
  assert.equal(statusText("x".repeat(61)), null);
  assert.equal(statusText("học shit quá"), "học **** quá");
  assert.equal(statusText(42), null);
  assert.equal(statusText(undefined), null);
});

test("status:set is taken once per five seconds per connection", () => {
  assert.equal(acceptStatus(undefined, "Tìm bạn học nhóm", 0), "Tìm bạn học nhóm");
  assert.equal(acceptStatus(1_000, "Lần hai", 1_000 + STATUS_GAP_MS - 1), null);
  assert.equal(acceptStatus(1_000, "Lần hai", 1_000 + STATUS_GAP_MS), "Lần hai");
  assert.equal(acceptStatus(undefined, { text: "x" }, 0), null);
});

test("the Plaza is always plaza; a zone or club at rest is its place", () => {
  assert.deepEqual(activityOf(facts({ place: "plaza", seat: "study:0:1", quiz: true, playing: true })), "plaza");
  assert.deepEqual(activityOf(facts()), "zone");
  assert.deepEqual(activityOf(facts({ place: "club" })), "club");
});

test("a public session shows when nothing else is going on", () => {
  assert.equal(activityOf(facts({ session: true })), "session");
  assert.equal(activityOf(facts({ session: true, quiz: true, playing: true })), "quiz");
  assert.equal(activityOf(facts({ place: "plaza", session: true })), "plaza");
});

test("a running game counts players and the host, not onlookers", () => {
  assert.equal(activityOf(facts({ quiz: true, playing: true })), "quiz");
  assert.equal(activityOf(facts({ quiz: true, host: true })), "quiz");
  assert.equal(activityOf(facts({ quiz: true })), "zone");
  assert.equal(activityOf(facts({ quiz: false, playing: true })), "zone");
});

test("a live lecture counts those seated in its rows and the host", () => {
  assert.equal(activityOf(facts({ lectureLive: true, seat: "lecture:0:3" })), "lecture");
  assert.equal(activityOf(facts({ lectureLive: true, host: true })), "lecture");
  assert.equal(activityOf(facts({ lectureLive: true })), "zone");
  assert.equal(activityOf(facts({ lectureLive: false, seat: "lecture:0:3" })), "zone");
});

test("joining a friend follows the door's rules and order", () => {
  assert.deepEqual(joinDecision({ kind: "plaza", full: false }), { canJoin: true, reason: null });
  assert.deepEqual(joinDecision({ kind: "plaza", full: true }), { canJoin: false, reason: "full" });
  const zone = { kind: "zone" as const, found: true, owner: false, holdsCourse: true, full: false };
  assert.deepEqual(joinDecision(zone), { canJoin: true, reason: null });
  assert.equal(joinDecision({ ...zone, holdsCourse: false }).reason, "no-course");
  assert.equal(joinDecision({ ...zone, holdsCourse: false, owner: true }).reason, null);
  assert.equal(joinDecision({ ...zone, found: false, holdsCourse: false }).reason, "not-found");
  assert.equal(joinDecision({ ...zone, holdsCourse: false, full: true }).reason, "no-course");
  assert.equal(joinDecision({ ...zone, full: true }).reason, "full");
  const club = { kind: "club" as const, found: true, owner: false, banned: false, private: false, member: false, full: false };
  assert.deepEqual(joinDecision(club), { canJoin: true, reason: null });
  assert.equal(joinDecision({ ...club, banned: true, private: true }).reason, "banned");
  assert.equal(joinDecision({ ...club, private: true }).reason, "private");
  assert.equal(joinDecision({ ...club, private: true, member: true }).reason, null);
  assert.equal(joinDecision({ ...club, private: true, banned: true, owner: true }).reason, null);
  assert.equal(joinDecision({ ...club, found: false }).reason, "not-found");
  assert.equal(joinDecision({ ...club, full: true }).reason, "full");
});

const entry = (userId: string, session: string, extra: Partial<PresenceEntry> = {}) => ({
  userId, name: userId, look: {}, activity: "plaza" as const, since: 0,
  place: { kind: "plaza" as const, id: "r1", title: "", channel: 1, roomId: "r1" }, at: { x: 0, z: 0 }, session, ...extra,
});

test("a new connection is hidden until its preference is read, then shows", () => {
  const index = new PresenceIndex();
  index.join(entry("u1", "r1:a"));
  assert.equal(index.get("u1")?.hidden, true);
  index.update("u1", "r1:a", { status: "Đang ôn thi", hidden: false });
  assert.deepEqual([index.get("u1")?.status, index.get("u1")?.hidden], ["Đang ôn thi", false]);
});

test("travel from the Plaza to a zone keeps one entry in either order, and leaving the old room does not drop the new one", () => {
  const index = new PresenceIndex();
  index.join(entry("u1", "r1:a"));
  index.update("u1", "r1:a", { status: "Rảnh", hidden: false });
  // the zone's join can land before the Plaza's leave: the new entry borrows the status and the visibility
  index.join(entry("u1", "z1:b", { place: { kind: "zone", id: "z-lan", title: "Khu của cô Lan", channel: null, roomId: "z1" } }));
  assert.equal(index.get("u1")?.place.kind, "zone");
  assert.deepEqual([index.get("u1")?.status, index.get("u1")?.hidden], ["Rảnh", false]);
  index.leave("u1", "r1:a");
  assert.equal(index.get("u1")?.session, "z1:b");
  index.leave("u1", "z1:b");
  assert.equal(index.get("u1"), undefined);
  assert.equal(index.size, 0);
});

test("updates reach only their own connection; a preference reaches all and their avatars", () => {
  const index = new PresenceIndex();
  const pushed: string[] = [];
  index.join(entry("u1", "r1:a", { push: (s) => pushed.push(`a:${s}`) }));
  index.join(entry("u1", "r2:b", { push: (s) => pushed.push(`b:${s}`) }));
  index.update("u1", "r1:a", { at: { x: 5, z: 6 } });
  index.update("u1", "gone:c", { at: { x: 9, z: 9 } });
  assert.deepEqual(index.get("u1")?.at, { x: 0, z: 0 });
  index.setPref("u1", { status: "Tìm bạn học nhóm", hidden: false });
  assert.deepEqual(pushed, ["a:Tìm bạn học nhóm", "b:Tìm bạn học nhóm"]);
  assert.equal(index.get("u1")?.hidden, false);
  index.setPref("u1", { hidden: true });
  assert.deepEqual(pushed.length, 2);
  assert.equal(index.get("u1")?.hidden, true);
  index.setPref("nobody", { status: "x" });
  assert.equal(index.get("nobody"), undefined);
});
