import assert from "node:assert/strict";
import { test } from "node:test";
import { campusPlan } from "../src/features.ts";

const f = (key: string, more: Record<string, unknown>) => ({ key, ...more });

test("a Plus-like snapshot maps to the campus plan", () => {
  const plan = campusPlan({
    features: [
      f("campus.zone.host", { type: "BOOLEAN", enabled: true }),
      f("campus.zone.capacity", { type: "LIMIT", enabled: true, limit: 40, unlimited: false }),
      f("campus.quiz.sessions", { type: "QUOTA", enabled: true, limit: 20, unlimited: false }),
      f("campus.events.scheduled", { type: "QUOTA", enabled: true, limit: 4, unlimited: false }),
      f("campus.lecture-hall", { type: "BOOLEAN", enabled: true }),
      f("campus.leaderboard", { type: "BOOLEAN", enabled: false }),
      f("recommendation.agent.requests", { type: "QUOTA", enabled: true, limit: 350 }),
    ],
  });
  assert.deepEqual(plan, {
    host: true, capacity: 40, quizSessions: 20, eventsScheduled: 4, lectureHall: true, leaderboard: false,
    club: { create: 0, capacity: 0, quizPerDay: 0, lecture: false, private: false },
  });
});

test("unlimited quotas stay unlimited and an unlimited capacity is capped", () => {
  const plan = campusPlan({
    features: [
      f("campus.zone.capacity", { enabled: true, unlimited: true, limit: null }),
      f("campus.quiz.sessions", { enabled: true, unlimited: true, limit: null }),
    ],
  });
  assert.equal(plan.capacity, 200);
  assert.equal(plan.quizSessions, Infinity);
});

test("a missing, disabled or malformed snapshot grants nothing", () => {
  const none = {
    host: false, capacity: 0, quizSessions: 0, eventsScheduled: 0, lectureHall: false, leaderboard: false,
    club: { create: 0, capacity: 0, quizPerDay: 0, lecture: false, private: false },
  };
  assert.deepEqual(campusPlan(null), none);
  assert.deepEqual(campusPlan({ features: "nope" }), none);
  assert.deepEqual(campusPlan({ features: [f("campus.zone.capacity", { enabled: false, limit: 40 })] }), none);
});
