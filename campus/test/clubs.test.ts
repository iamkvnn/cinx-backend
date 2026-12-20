import assert from "node:assert/strict";
import { test } from "node:test";
import { clubText, mayEnter, maskWords, newCode, SUBTITLE_MAX, TITLE_MAX } from "../src/clubs.ts";
import { campusPlan } from "../src/features.ts";
import { periodOf } from "../src/quota.ts";

test("a club name is trimmed and refused when empty, too long or filtered", () => {
  assert.equal(clubText("  Nhóm   ôn  thi ", TITLE_MAX, true), "Nhóm ôn thi");
  assert.equal(clubText("", TITLE_MAX, true), null);
  assert.equal(clubText(undefined, TITLE_MAX, true), null);
  assert.equal(clubText("x".repeat(49), TITLE_MAX, true), null);
  assert.equal(clubText("ẩ".repeat(48), TITLE_MAX, true), "ẩ".repeat(48));
  assert.equal(clubText("fuck club", TITLE_MAX, true), null);
  assert.equal(clubText(42, TITLE_MAX, true), null);
  assert.equal(clubText(undefined, SUBTITLE_MAX, false), "");
});

test("the word filter covers texts longer than a chat line", () => {
  const long = `${"học ".repeat(40)}shit`;
  assert.ok(maskWords(long).endsWith("****"));
  assert.equal(maskWords("Shakespeare là ai"), "Shakespeare là ai");
});

test("TC-CMP-03-02 who may enter a club", () => {
  const pub = { ownerId: "o", privacy: "public" }, priv = { ownerId: "o", privacy: "private" };
  assert.equal(mayEnter(pub, "u", false, false), true);
  assert.equal(mayEnter(pub, "u", false, true), false);
  assert.equal(mayEnter(priv, "u", false, false), false);
  assert.equal(mayEnter(priv, "u", true, false), true);
  assert.equal(mayEnter(priv, "u", true, true), false);
  assert.equal(mayEnter(priv, "o", false, false), true);
});

test("a join code is eight unambiguous characters", () => {
  for (let i = 0; i < 50; i++) assert.match(newCode(), /^[A-HJ-NP-Z2-9]{8}$/);
});

test("TC-CMP-04-01 a daily quota counts per Vietnam day, a monthly one per Vietnam month", () => {
  const night = new Date("2026-11-30T20:00:00Z"); // 03:00 on 1 December in Vietnam
  assert.equal(periodOf(night, "day"), "2026-12-01");
  assert.equal(periodOf(night), "2026-12");
  const lastSecond = new Date("2026-11-30T16:59:59Z"); // 23:59:59 on 30 November in Vietnam
  assert.equal(periodOf(lastSecond, "day"), "2026-11-30");
  assert.equal(periodOf(lastSecond), "2026-11");
});

test("the club plan maps the club keys; an unlimited daily quiz is null", () => {
  const f = (key: string, more: Record<string, unknown>) => ({ key, ...more });
  const plan = campusPlan({
    features: [
      f("campus.club.create", { type: "LIMIT", enabled: true, limit: 3, unlimited: false }),
      f("campus.club.capacity", { type: "LIMIT", enabled: true, limit: 30, unlimited: false }),
      f("campus.club.quiz", { type: "QUOTA", enabled: true, limit: null, unlimited: true }),
      f("campus.club.lecture", { type: "BOOLEAN", enabled: true }),
      f("campus.club.private", { type: "BOOLEAN", enabled: false }),
    ],
  });
  assert.deepEqual(plan.club, { create: 3, capacity: 30, quizPerDay: null, lecture: true, private: false });
  assert.equal(campusPlan({ features: [f("campus.club.quiz", { enabled: true, limit: 5 })] }).club.quizPerDay, 5);
});
