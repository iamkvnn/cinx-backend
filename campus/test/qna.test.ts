import assert from "node:assert/strict";
import { test } from "node:test";
import { ownerCourse, QNA_GAP_MS, qnaAllowed } from "../src/rooms/qna.ts";

test("one Q&A notice per user every 30 s", () => {
  assert.equal(qnaAllowed(undefined, 1000), true);
  assert.equal(qnaAllowed(1000, 1000 + QNA_GAP_MS - 1), false);
  assert.equal(qnaAllowed(1000, 1000 + QNA_GAP_MS), true);
});

test("the notice names only one of the zone owner's courses, with learning's title", () => {
  const courses = [{ courseId: "c-1", title: "SQL" }, { courseId: "c-2", title: "Python" }];
  assert.deepEqual(ownerCourse(courses, "c-2"), { courseId: "c-2", title: "Python" });
  assert.equal(ownerCourse(courses, "c-9"), null);
  assert.equal(ownerCourse(courses, undefined), null);
  assert.equal(ownerCourse([], "c-1"), null);
});
