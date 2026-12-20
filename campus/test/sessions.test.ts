import assert from "node:assert/strict";
import { test } from "node:test";
import { INVITE_TTL_MS, SESSION_CHAT_KEEP, SESSION_CHAT_MAX, SESSION_PINS_MAX, SESSIONS_PER_ROOM, Sessions } from "../src/rooms/sessions.ts";
import { CHAT_GAP_MS } from "../src/rooms/rules.ts";

const lesson = (n: number) => ({ courseId: "c-1", lessonId: `l-${n}`, title: `Bài ${n}`, type: "VIDEO" });
const opened = (s: Sessions, member: string, title = "Ôn chương 3") => {
  const r = s.open(member, title);
  assert.ok(r.ok);
  return r.session;
};

test("TC-CMP-11-01 anyone opens a session with a filtered title; one session per person", () => {
  const s = new Sessions();
  const a = opened(s, "a", "  Ôn   shit chương 3 ");
  assert.equal(a.title, "Ôn **** chương 3");
  assert.equal(a.owner, "a");
  assert.deepEqual(s.open("a", "Nữa"), { ok: false, reason: "in-session" });
  assert.deepEqual(s.open("b", "   "), { ok: false, reason: "title" });
  assert.deepEqual(s.open("b", 7), { ok: false, reason: "title" });
  assert.equal(opened(s, "b", "x".repeat(80)).title.length, 60);
});

test("a room holds twenty public sessions", () => {
  const s = new Sessions();
  for (let i = 0; i < SESSIONS_PER_ROOM; i++) opened(s, `m${i}`);
  assert.deepEqual(s.open("late", "Thêm"), { ok: false, reason: "limit" });
  assert.equal(s.list().length, SESSIONS_PER_ROOM);
});

test("TC-CMP-11-01 joining lists the member; a second session or an unknown one is refused", () => {
  const s = new Sessions();
  const a = opened(s, "a");
  assert.ok(s.join("b", a.id).ok);
  assert.deepEqual(s.list(), [{ id: a.id, title: "Ôn chương 3", owner: "a", members: 2, studying: null }]);
  assert.deepEqual(s.join("b", a.id), { ok: false, reason: "in-session" });
  assert.deepEqual(s.join("c", "nope"), { ok: false, reason: "not-found" });
  assert.deepEqual(s.join("c", undefined), { ok: false, reason: "not-found" });
});

test("the earliest member owns the session when the owner leaves; the last one out closes it", () => {
  const s = new Sessions();
  const a = opened(s, "a");
  s.join("b", a.id);
  s.join("c", a.id);
  assert.deepEqual(s.leave("a"), { session: a, closed: false });
  assert.equal(a.owner, "b");
  s.leave("b");
  assert.equal(s.leave("c")?.closed, true);
  assert.equal(s.get(a.id), undefined);
  assert.equal(s.leave("c"), null);
  assert.ok(s.open("a", "Lại").ok);
});

test("the owner or the host closes a session and removes a member; nobody else", () => {
  const s = new Sessions();
  const a = opened(s, "a");
  s.join("b", a.id);
  s.join("c", a.id);
  assert.deepEqual(s.remove("b", "c", false), { ok: false, reason: "not-allowed" });
  assert.deepEqual(s.remove("a", "a", false), { ok: false, reason: "not-found" });
  assert.ok(s.remove("a", "c", false).ok);
  assert.equal(s.of("c"), undefined);
  assert.deepEqual(s.close("b", a.id, false), { ok: false, reason: "not-allowed" });
  const closed = s.close("host", a.id, true);
  assert.ok(closed.ok && closed.members.join() === "a,b");
  assert.equal(s.of("a"), undefined);
  assert.deepEqual(s.list(), []);
});

test("TC-CMP-11-02 five lessons at most, none twice; the pinner, the owner or the host takes one down", () => {
  const s = new Sessions();
  const a = opened(s, "a");
  s.join("b", a.id);
  s.join("c", a.id);
  assert.deepEqual(s.pin("out", lesson(1)), { ok: false, reason: "not-member" });
  for (let i = 1; i <= SESSION_PINS_MAX; i++) assert.ok(s.pin("b", lesson(i)).ok);
  assert.deepEqual(s.pin("a", lesson(1)), { ok: false, reason: "duplicate" });
  assert.deepEqual(s.pin("a", lesson(9)), { ok: false, reason: "limit" });
  assert.deepEqual(s.unpin("c", "l-1", false), { ok: false, reason: "not-allowed" });
  assert.deepEqual(s.unpin("c", "l-404", false), { ok: false, reason: "not-found" });
  assert.ok(s.unpin("b", "l-1", false).ok);
  assert.ok(s.unpin("a", "l-2", false).ok);
  assert.ok(s.unpin("c", "l-3", true).ok);
  assert.deepEqual(a.pins.map((p) => p.lessonId), ["l-4", "l-5"]);
  assert.equal(a.pins[0].by, "b");
  assert.equal(s.list()[0].studying, "Bài 4");
});

test("session chat is filtered, capped at 300 characters, paced, and keeps the last hundred lines", () => {
  const s = new Sessions();
  const a = opened(s, "a");
  assert.equal(s.say("out", "Out", "hi", 0), null);
  assert.equal(s.say("a", "An", "x".repeat(400), 0)?.line.text.length, SESSION_CHAT_MAX);
  assert.equal(s.say("a", "An", "nhanh quá", CHAT_GAP_MS - 1), null);
  assert.equal(s.say("a", "An", "   ", CHAT_GAP_MS), null);
  assert.equal(s.say("a", "An", "fuck bài này", CHAT_GAP_MS)?.line.text, "**** bài này");
  for (let i = 2; i < SESSION_CHAT_KEEP + 10; i++) s.say("a", "An", `dòng ${i}`, i * CHAT_GAP_MS);
  assert.equal(a.chat.length, SESSION_CHAT_KEEP);
  assert.equal(a.chat.at(-1)?.text, `dòng ${SESSION_CHAT_KEEP + 9}`);
});

test("TC-CMP-11-05 an accepted invite opens an unlisted session of two; nobody joins it and the host cannot close it", () => {
  const s = new Sessions();
  assert.ok(s.invite("a", "b", 0).ok);
  assert.deepEqual(s.invite("a", "b", 1000), { ok: false, reason: "duplicate" });
  assert.deepEqual(s.invite("a", "a", 0), { ok: false, reason: "not-found" });
  const r = s.answer("b", "a", true, 5000);
  assert.ok(r.ok && r.session);
  assert.deepEqual(r.session.members, ["a", "b"]);
  assert.equal(r.session.private, true);
  assert.deepEqual(s.list(), []);
  assert.deepEqual(s.join("c", r.session.id), { ok: false, reason: "private" });
  assert.deepEqual(s.close("host", r.session.id, true), { ok: false, reason: "not-allowed" });
  assert.deepEqual(s.remove("host", "b", true), { ok: false, reason: "not-allowed" });
  assert.deepEqual(s.invite("c", "a", 6000), { ok: false, reason: "busy" });
  assert.deepEqual(s.invite("a", "c", 6000), { ok: false, reason: "in-session" });
});

test("TC-CMP-11-05 an invite lapses after thirty seconds, is used once, and a decline opens nothing", () => {
  const s = new Sessions();
  s.invite("a", "b", 0);
  assert.deepEqual(s.answer("b", "a", true, INVITE_TTL_MS + 1), { ok: false, reason: "expired" });
  assert.deepEqual(s.answer("b", "a", true, 1), { ok: false, reason: "not-found" });
  assert.ok(s.invite("a", "b", INVITE_TTL_MS + 2).ok);
  assert.deepEqual(s.answer("b", "a", false, INVITE_TTL_MS + 3), { ok: true, session: null });
  assert.deepEqual(s.answer("c", "a", true, 0), { ok: false, reason: "not-found" });
  s.invite("a", "b", 100_000);
  s.leave("a");
  assert.deepEqual(s.answer("b", "a", true, 100_001), { ok: false, reason: "not-found" });
});

test("the Plaza has private sessions only", () => {
  const s = new Sessions(false);
  assert.deepEqual(s.open("a", "Ôn thi"), { ok: false, reason: "private-only" });
  s.invite("a", "b", 0);
  assert.ok(s.answer("b", "a", true, 1).ok);
});
