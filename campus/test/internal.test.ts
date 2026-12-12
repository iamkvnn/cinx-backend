import assert from "node:assert/strict";
import { test } from "node:test";
import * as internal from "../src/internal.js";

test("every internal call carries a token issued for the service it goes to", async () => {
  const realFetch = globalThis.fetch;
  let carried = "";
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    if (init.method === "POST") {
      const audience = new URLSearchParams(String(init.body)).get("audience");
      return new Response(JSON.stringify({ access_token: `token-for-${audience}`, expires_in: 300 }), { status: 200 });
    }
    carried = (init.headers as Record<string, string>).authorization;
    return new Response(JSON.stringify({ data: { userIds: [], courses: [] } }), { status: 200 });
  }) as unknown as typeof fetch;
  try {
    const calls: [string, () => Promise<unknown>][] = [
      ["learning", () => internal.holdsCourseOf("i1", "u1")],
      ["learning", () => internal.instructorIdsOf("c1")],
      ["learning", () => internal.lessonOf("c1", "l1")],
      ["learning", () => internal.videoOf("c1", "l1")],
      ["learning", () => internal.enrolledVideoLessons("u1")],
      ["learning", () => internal.taughtVideoLessons("i1")],
      ["learning", () => internal.learnerCountOf("i1")],
      ["learning", () => internal.learnerIdsOf("i1")],
      ["learning", () => internal.coursesOf("i1", "u1")],
      ["learning", () => internal.courseLearnerIds("c1")],
      ["commerce", () => internal.entitlementSnapshot("u1")],
      ["user", () => internal.profileNameOf("u1")],
      ["user", () => internal.friendIdsOf("u1")],
    ];
    for (const [target, call] of calls) {
      carried = "";
      await call();
      assert.equal(carried, `Bearer token-for-cinx-${target}-internal`, String(call));
    }
  } finally {
    globalThis.fetch = realFetch;
  }
});
