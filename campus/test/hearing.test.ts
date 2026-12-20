import assert from "node:assert/strict";
import { test } from "node:test";
import { audibleSet, subscriptionDiff, voiceGroup, type Hearer } from "../src/rooms/hearing.ts";
import { EARSHOT } from "../src/rooms/rules.ts";

const room = (entries: Record<string, [number, number, string | null]>) =>
  new Map<string, Hearer>(Object.entries(entries).map(([id, [x, z, group]]) => [id, { x, z, group }]));
const heard = (id: string, players: Map<string, Hearer>) => [...audibleSet(id, players)].sort();

test("walkers hear each other within earshot and not beyond", () => {
  const players = room({ me: [0, 0, null], near: [EARSHOT, 0, null], far: [-EARSHOT - 0.1, 0, null] });
  assert.deepEqual(heard("me", players), ["near"]);
  assert.deepEqual(heard("far", players), []);
});

test("TC-CMP-07-02 a group hears only itself, and is not overheard from another group or by walkers", () => {
  const players = room({ a: [0, 0, "quiz"], b: [3, 0, "quiz"], c: [2, 0, "lecture"], walker: [1, 0, null] });
  assert.deepEqual(heard("a", players), ["b"]);
  assert.deepEqual(heard("c", players), []);
  assert.deepEqual(heard("walker", players), []);
});

test("a group hears its members however far apart they stand", () => {
  const players = room({ host: [0, 0, "lecture"], back: [30, 0, "lecture"], out: [1, 0, null] });
  assert.deepEqual(heard("back", players), ["host"]);
  assert.deepEqual(heard("host", players), ["back"]);
});

test("an unknown listener hears nobody", () => {
  assert.deepEqual(heard("ghost", room({ a: [0, 0, null] })), []);
});

test("the group: quiz before lecture before session; the host joins the quiz, else the live lecture", () => {
  const base = { seat: "", host: false, playing: false, quiz: false, lectureLive: false, session: "" };
  assert.equal(voiceGroup(base), null);
  assert.equal(voiceGroup({ ...base, quiz: true, playing: true, lectureLive: true, seat: "lecture:0:0" }), "quiz");
  assert.equal(voiceGroup({ ...base, quiz: true }), null);
  assert.equal(voiceGroup({ ...base, quiz: true, host: true, lectureLive: true }), "quiz");
  assert.equal(voiceGroup({ ...base, lectureLive: true, seat: "lecture:2:3" }), "lecture");
  assert.equal(voiceGroup({ ...base, lectureLive: true, host: true }), "lecture");
  assert.equal(voiceGroup({ ...base, seat: "lecture:2:3" }), null);
  assert.equal(voiceGroup({ ...base, session: "s4" }), "session:s4");
  assert.equal(voiceGroup({ ...base, session: "s4", lectureLive: true, seat: "lecture:0:0" }), "lecture");
  assert.equal(voiceGroup({ ...base, session: "s4", quiz: true, playing: true }), "quiz");
});

test("subscriptions change only for speakers that came, went or republished", () => {
  const had = new Map([["a", "TR_a"], ["b", "TR_b"], ["c", "TR_c1"]]);
  const want = new Map([["a", "TR_a"], ["c", "TR_c2"], ["d", "TR_d"]]);
  const { add, drop } = subscriptionDiff(had, want);
  assert.deepEqual(add.sort(), ["TR_c2", "TR_d"]);
  assert.deepEqual(drop.sort(), ["TR_b", "TR_c1"]);
  assert.deepEqual(subscriptionDiff(want, new Map(want)), { add: [], drop: [] });
});
