import assert from "node:assert/strict";
import { test } from "node:test";
import { entitlementSnapshot, friendIdsOf, instructorIdsOf } from "../src/internal.js";

test("each service is called with a token issued for it", async () => {
  const realFetch = globalThis.fetch;
  const calls: string[] = [];
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    if (init.method === "POST") {
      const audience = new URLSearchParams(String(init.body)).get("audience");
      return new Response(JSON.stringify({ access_token: `token-for-${audience}`, expires_in: 300 }), { status: 200 });
    }
    calls.push((init.headers as Record<string, string>).authorization);
    return new Response(JSON.stringify({ data: { userIds: [] } }), { status: 200 });
  }) as unknown as typeof fetch;
  try {
    await instructorIdsOf("c1");
    await entitlementSnapshot("u1");
    await friendIdsOf("u1");
    assert.deepEqual(calls, ["learning", "commerce", "user"].map((s) => `Bearer token-for-cinx-${s}-internal`));
  } finally {
    globalThis.fetch = realFetch;
  }
});
