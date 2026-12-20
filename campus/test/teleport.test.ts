import assert from "node:assert/strict";
import { test } from "node:test";
import { acceptMove, acceptTeleport, insideBounds, PLAZA_BOUNDS, PLAZA_RADIUS, TELEPORT_GAP_MS, ZONE_BOUNDS } from "../src/rooms/rules.ts";

test("a point inside the Plaza disc is accepted, one outside is not", () => {
  assert.deepEqual(acceptTeleport(undefined, { x: 10, z: -20 }, 0, PLAZA_BOUNDS), { x: 10, z: -20 });
  assert.deepEqual(acceptTeleport(undefined, { x: PLAZA_RADIUS, z: 0 }, 0, PLAZA_BOUNDS), { x: PLAZA_RADIUS, z: 0 });
  assert.equal(acceptTeleport(undefined, { x: 30, z: 30 }, 0, PLAZA_BOUNDS), null);
});

test("a zone teleport must stay inside the hedge", () => {
  assert.ok(insideBounds(ZONE_BOUNDS, 29.4, -23.4));
  assert.ok(!insideBounds(ZONE_BOUNDS, 29.5, 0));
  assert.equal(acceptTeleport(undefined, { x: 0, z: 24 }, 0, ZONE_BOUNDS), null);
});

test("non-numeric or infinite targets are rejected", () => {
  assert.equal(acceptTeleport(undefined, { x: "1", z: 0 }, 0, PLAZA_BOUNDS), null);
  assert.equal(acceptTeleport(undefined, { x: NaN, z: 0 }, 0, PLAZA_BOUNDS), null);
  assert.equal(acceptTeleport(undefined, { x: 0, z: Infinity }, 0, PLAZA_BOUNDS), null);
});

test("TC-CMP-01-03 a second teleport within 2 s is refused, after 2 s it is accepted", () => {
  assert.equal(acceptTeleport(1000, { x: 1, z: 1 }, 1000 + TELEPORT_GAP_MS - 1, PLAZA_BOUNDS), null);
  assert.deepEqual(acceptTeleport(1000, { x: 1, z: 1 }, 1000 + TELEPORT_GAP_MS, PLAZA_BOUNDS), { x: 1, z: 1 });
});

test("a move right after a teleport is judged from the new spot", () => {
  const to = acceptTeleport(undefined, { x: 30, z: 0 }, 5000, PLAZA_BOUNDS)!;
  const baseline = { ...to, at: 5000 };
  assert.deepEqual(acceptMove(baseline, { x: 30.4, z: 0 }, 5100), { x: 30.4, z: 0 });
  // the old spot is now out of reach
  assert.equal(acceptMove(baseline, { x: 0, z: 0 }, 5100), null);
});
