import assert from "node:assert/strict";
import { test } from "node:test";
import { Decoder, Encoder, StateView } from "@colyseus/schema";
import { INTEREST_ADD, INTEREST_DROP, interestDelta, SpatialGrid } from "../src/rooms/rules.ts";
import { PlazaState, Player } from "../src/rooms/schema.ts";

const at = (entries: Record<string, [number, number]>) =>
  new Map(Object.entries(entries).map(([id, [x, z]]) => [id, { x, z }]));

test("a viewer always sees itself, even alone", () => {
  assert.deepEqual(interestDelta("me", at({ me: [0, 0] }), new Set()), { added: ["me"], dropped: [] });
  assert.deepEqual(interestDelta("me", at({ me: [0, 0] }), new Set(["me"])), { added: [], dropped: [] });
});

test("players within 30 m come into view, farther ones do not", () => {
  const players = at({ me: [0, 0], near: [INTEREST_ADD, 0], far: [INTEREST_ADD + 0.1, 0] });
  assert.deepEqual(interestDelta("me", players, new Set(["me"])), { added: ["near"], dropped: [] });
});

test("a visible player between 30 and 36 m stays; beyond 36 m it is dropped", () => {
  const seen = new Set(["me", "edge", "gone"]);
  const players = at({ me: [0, 0], edge: [0, INTEREST_DROP], gone: [0, INTEREST_DROP + 0.1] });
  assert.deepEqual(interestDelta("me", players, seen), { added: [], dropped: ["gone"] });
});

test("a player not yet visible in the 30-36 m band stays hidden", () => {
  const players = at({ me: [0, 0], band: [33, 0] });
  assert.deepEqual(interestDelta("me", players, new Set(["me"])), { added: [], dropped: [] });
});

test("players who left the room are dropped", () => {
  assert.deepEqual(interestDelta("me", at({ me: [0, 0] }), new Set(["me", "left"])), { added: [], dropped: ["left"] });
});

test("the Plaza state ships only the players a client's StateView holds", () => {
  const state = new PlazaState();
  state.channel = 1;
  const place = (id: string, x: number) => {
    const p = new Player();
    Object.assign(p, { userId: id, name: id, x, z: 0 });
    state.players.set(id, p);
  };
  place("a", 0);
  place("b", 10);
  place("c", 80);
  const encoder = new Encoder(state);
  const view = new StateView();
  view.add(state.players.get("a")!);
  view.add(state.players.get("b")!);

  const shared = encoder.encodeAll();
  encoder.sharedBuffer.set(shared);
  const bytes = encoder.encodeAllView(view, shared.byteLength, { offset: shared.byteLength });
  const decoded = new PlazaState();
  new Decoder(decoded).decode(bytes);

  assert.equal(decoded.channel, 1);
  assert.deepEqual([...decoded.players.keys()].sort(), ["a", "b"]);
});

test("a grid finds everyone within the radius, across cell borders and negative coordinates", () => {
  const players = at({ a: [-0.1, -0.1], b: [29.9, 0], c: [-29.9, 29.9], d: [60, 60], e: [-61, 0] });
  const grid = new SpatialGrid(players, INTEREST_ADD);
  const found = new Set(grid.near(0, 0, INTEREST_ADD));
  for (const id of ["a", "b", "c"]) assert.ok(found.has(id), id);
  assert.ok(!found.has("d") && !found.has("e"));
});

test("interestDelta gives the same answer with a grid as without one", () => {
  let seed = 7;
  const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
  const players = new Map(Array.from({ length: 200 }, (_, i) => [`p${i}`, { x: rand() * 160 - 80, z: rand() * 160 - 80 }] as const));
  const grid = new SpatialGrid(players, INTEREST_ADD);
  for (const viewer of ["p0", "p50", "p199"]) {
    const seen = new Set([viewer, ...[...players.keys()].filter(() => rand() < 0.2), "gone"]);
    const plain = interestDelta(viewer, players, seen);
    const gridded = interestDelta(viewer, players, seen, INTEREST_ADD, INTEREST_DROP, grid);
    assert.deepEqual([...gridded.added].sort(), [...plain.added].sort());
    assert.deepEqual([...gridded.dropped].sort(), [...plain.dropped].sort());
  }
});
