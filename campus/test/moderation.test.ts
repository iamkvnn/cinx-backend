import assert from "node:assert/strict";
import { test } from "node:test";
import { banView } from "../src/clubs.ts";
import { reportDecision, REPORTS_PER_SESSION, rosterOf } from "../src/rooms/moderation.ts";

const person = (userId: string, name: string, extra: { hand?: boolean; connected?: boolean; seat?: string } = {}) =>
  ({ userId, name, top: "#3b82f6", seat: extra.seat ?? "", hand: extra.hand ?? false, connected: extra.connected ?? true });

test("the roster lists everyone connected, raised hands first in the order they went up, then by name", () => {
  const players = new Map([
    ["s1", person("u1", "Vy")],
    ["s2", person("u2", "An", { hand: true })],
    ["s3", person("u3", "Bảo", { hand: true, seat: "lecture:0:1" })],
    ["s4", person("u4", "Ánh")],
    ["s5", person("host", "Cô Nhung")],
  ]);
  const since = new Map([["s2", 2_000], ["s3", 1_000]]);
  const roster = rosterOf(players, since, "host");
  assert.deepEqual(roster.map((r) => r.name), ["Bảo", "An", "Ánh", "Cô Nhung", "Vy"]);
  assert.deepEqual(roster.slice(0, 2).map((r) => r.handAt), [1_000, 2_000]);
  assert.equal(roster[0].seat, "lecture:0:1");
  assert.equal(roster.find((r) => r.userId === "u1")?.handAt, null);
  assert.equal(roster.find((r) => r.userId === "host")?.host, true);
  assert.equal(roster.filter((r) => r.host).length, 1);
});

test("the roster leaves out someone whose connection dropped and ignores a stale hand time", () => {
  const players = new Map([
    ["s1", person("u1", "Vy", { connected: false })],
    ["s2", person("u2", "An")],
  ]);
  const roster = rosterOf(players, new Map([["s2", 5_000]]), "host");
  assert.deepEqual(roster.map((r) => r.sessionId), ["s2"]);
  assert.equal(roster[0].hand, false);
  assert.equal(roster[0].handAt, null);
});

test("TC-CMP-10-03 a report is stored once per target and capped per connection", () => {
  assert.equal(reportDecision(new Set(), "u1"), "store");
  assert.equal(reportDecision(new Set(["u1"]), "u1"), "repeat");
  const many = new Set(Array.from({ length: REPORTS_PER_SESSION }, (_, i) => `u${i + 10}`));
  assert.equal(reportDecision(many, "u1"), "limit");
  assert.equal(reportDecision(many, "u10"), "repeat");
});

test("a ban shows the name it kept, or an empty one", () => {
  const at = new Date("2026-11-10T08:00:00Z");
  assert.deepEqual(banView({ userId: "u1", userName: "Khoa", bannedAt: at }), { userId: "u1", name: "Khoa", bannedAt: "2026-11-10T08:00:00.000Z" });
  assert.equal(banView({ userId: "u2", userName: null, bannedAt: at }).name, "");
});
