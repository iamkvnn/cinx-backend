import assert from "node:assert/strict";
import { test } from "node:test";
import { DEFAULT_EARSHOT, parseEarshot } from "../src/config.ts";
import { acceptMove, clampTo, EARSHOT, MAX_SPEED, PLAZA_BOUNDS, PLAZA_RADIUS, sanitizeChat, sanitizeLook, withinEarshot, ZONE_BOUNDS } from "../src/rooms/rules.ts";

test("TC-CMP-01-03 a step reachable at walking speed is accepted", () => {
  assert.deepEqual(acceptMove({ x: 0, z: 0, at: 1000 }, { x: 0.5, z: 0 }, 1100), { x: 0.5, z: 0 });
});

test("a teleport is rejected", () => {
  assert.equal(acceptMove({ x: 0, z: 0, at: 1000 }, { x: 10, z: 0 }, 1100), null);
});

test("a long gap allows a proportionally longer step", () => {
  const ok = acceptMove({ x: 0, z: 0, at: 0 }, { x: MAX_SPEED * 2, z: 0 }, 2000);
  assert.deepEqual(ok, { x: MAX_SPEED * 2, z: 0 });
});

test("non-numeric or infinite coordinates are rejected", () => {
  assert.equal(acceptMove({ x: 0, z: 0, at: 0 }, { x: "1", z: 0 }, 100), null);
  assert.equal(acceptMove({ x: 0, z: 0, at: 0 }, { x: Infinity, z: 0 }, 100), null);
});

test("positions outside the Plaza are pulled back to its edge", () => {
  const p = clampTo(PLAZA_BOUNDS, PLAZA_RADIUS * 2, 0);
  assert.equal(p.x, PLAZA_RADIUS);
  assert.equal(p.z, 0);
});

test("positions outside a zone are pulled back inside its hedge", () => {
  assert.deepEqual(clampTo(ZONE_BOUNDS, 100, -100), { x: 29.4, z: -23.4 });
  assert.deepEqual(acceptMove({ x: 29, z: 0, at: 0 }, { x: 30, z: 0 }, 200, ZONE_BOUNDS), { x: 29.4, z: 0 });
});

test("earshot ends at the configured distance", () => {
  assert.equal(withinEarshot({ x: 0, z: 0 }, { x: EARSHOT, z: 0 }), true);
  assert.equal(withinEarshot({ x: 0, z: 0 }, { x: EARSHOT + 0.1, z: 0 }), false);
});

test("the earshot comes from CAMPUS_EARSHOT: 16 when unset or wrong, never above what a client can see", () => {
  assert.equal(DEFAULT_EARSHOT, 16);
  assert.equal(parseEarshot(undefined), 16);
  assert.equal(parseEarshot(""), 16);
  assert.equal(parseEarshot("abc"), 16);
  assert.equal(parseEarshot("0"), 16);
  assert.equal(parseEarshot("-5"), 16);
  assert.equal(parseEarshot("24"), 24);
  assert.equal(parseEarshot("500"), 30);
});

test("chat is trimmed, capped and masked", () => {
  assert.equal(sanitizeChat("  xin   chào  "), "xin chào");
  assert.equal(sanitizeChat("   "), null);
  assert.equal(sanitizeChat(42), null);
  assert.equal(sanitizeChat("a".repeat(500))?.length, 120);
  assert.equal(sanitizeChat("vcl thật"), "*** thật");
  // a blocked word inside a longer word is left alone
  assert.equal(sanitizeChat("admin"), "admin");
});

test("an unknown look falls back to the defaults", () => {
  const fallback = { skin: "#f1c27d", hair: "short", hairColor: "#4a3226", top: "#4f8fe8", bottom: "#2f3a56", accessory: "none", outfit: "tee" };
  assert.deepEqual(sanitizeLook({ skin: "green", hair: "mohawk", top: "red", accessory: "crown", outfit: "cape" }), fallback);
  const look = { skin: "#7a4a33", hair: "curly", hairColor: "#b8452f", top: "#ec6a5c", bottom: "#e9e2d0", accessory: "glasses", outfit: "hoodie" };
  assert.deepEqual(sanitizeLook(look), look);
  // a look from the first character set keeps its colour and hat
  assert.deepEqual(sanitizeLook({ shape: "bun", color: "#ec6a5c", hat: "cap" }), { ...fallback, top: "#ec6a5c", accessory: "cap" });
});

test("TC-CMP-04-04 pads split the arena in quarters around the podium", async () => {
  const { padAt, ARENA } = await import("../src/rooms/rules.ts");
  assert.equal(padAt(ARENA.x, ARENA.z), -1);
  assert.equal(padAt(ARENA.x + 3, ARENA.z + 3), 0);
  assert.equal(padAt(ARENA.x + 3, ARENA.z - 3), 1);
  assert.equal(padAt(ARENA.x - 3, ARENA.z - 3), 2);
  assert.equal(padAt(ARENA.x - 3, ARENA.z + 3), 3);
  assert.equal(padAt(ARENA.x + 20, ARENA.z), -1);
});

test("the host's questions are validated and trimmed", async () => {
  const { sanitizeQuiz } = await import("../src/rooms/rules.ts");
  const q = { question: "  Hook nào lưu state? ", options: ["useEffect", "useState", "useMemo", "useRef"], answer: 1 };
  assert.deepEqual(sanitizeQuiz([q]), [{ ...q, question: "Hook nào lưu state?" }]);
  assert.equal(sanitizeQuiz([]), null);
  assert.equal(sanitizeQuiz([{ ...q, options: ["a", "b", "c"] }]), null);
  assert.equal(sanitizeQuiz([{ ...q, answer: 4 }]), null);
  assert.equal(sanitizeQuiz([{ ...q, options: ["a", "", "c", "d"] }]), null);
  assert.equal(sanitizeQuiz(Array(11).fill(q)), null);
});

test("TC-CMP-05-03 seats sit beside their tables and in rows before the screen", async () => {
  const { ZONE_SEATS } = await import("../src/rooms/rules.ts");
  assert.equal(Object.values(ZONE_SEATS).filter((s) => s.kind === "lecture").length, 15);
  assert.equal(Object.values(ZONE_SEATS).filter((s) => s.kind === "study").length, 12);
});

test("slides must be http(s) images from the allowed origins", async () => {
  const { sanitizeSlides } = await import("../src/rooms/rules.ts");
  const origin = "https://media.example.com";
  assert.deepEqual(sanitizeSlides([`${origin}/learning/a.png`], [origin]), [`${origin}/learning/a.png`]);
  assert.equal(sanitizeSlides(["https://evil.example.com/a.png"], [origin]), null);
  assert.equal(sanitizeSlides(["javascript:alert(1)"], []), null);
  assert.equal(sanitizeSlides("nope", []), null);
  assert.deepEqual(sanitizeSlides(undefined, []), []);
  assert.equal(sanitizeSlides(Array(31).fill(`${origin}/a.png`), [origin]), null);
});

test("TC-CMP-08-01 an event needs a kind, a title, a near future start and a sane length", async () => {
  const { validateEvent } = await import("../src/rooms/rules.ts");
  const now = new Date("2026-11-02T10:00:00Z");
  const ok = validateEvent({ title: " Quiz tuần 4 ", kind: "quiz", startsAt: "2026-11-02T12:00:00Z", durationMinutes: 45 }, now);
  assert.ok(!("error" in ok));
  assert.equal(ok.title, "Quiz tuần 4");
  assert.equal(ok.endsAt.toISOString(), "2026-11-02T12:45:00.000Z");
  const base = { title: "x", kind: "quiz", startsAt: "2026-11-02T12:00:00Z", durationMinutes: 45 };
  assert.ok("error" in validateEvent({ ...base, title: " " }, now));
  assert.ok("error" in validateEvent({ ...base, kind: "party" }, now));
  assert.ok("error" in validateEvent({ ...base, startsAt: "2026-11-02T09:00:00Z" }, now));
  assert.ok("error" in validateEvent({ ...base, startsAt: "2027-03-01T00:00:00Z" }, now));
  assert.ok("error" in validateEvent({ ...base, durationMinutes: 5 }, now));
  assert.ok("error" in validateEvent({ ...base, startsAt: "soon" }, now));
});
