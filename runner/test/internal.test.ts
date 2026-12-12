import assert from "node:assert/strict";
import { beforeEach, test } from "node:test";
import { clearBundleCache, fetchBundle } from "../src/internal.ts";
import { config } from "../src/config.ts";
import { programBundle } from "./fixtures.ts";

const envelope = (data: unknown) => new Response(JSON.stringify({ success: true, message: "ok", data }), { status: 200 });
const opts = (fetchImpl: typeof fetch) => ({ fetchImpl, token: async () => "tok", sleep: async () => {}, baseUrl: "http://learning" });

beforeEach(() => clearBundleCache());

test("the bundle is fetched with the service token and cached by content hash", async () => {
  const calls: { url: string; auth: string }[] = [];
  const fetchImpl = (async (url: string, init: RequestInit) => {
    calls.push({ url, auth: (init.headers as Record<string, string>).authorization });
    return envelope(programBundle);
  }) as unknown as typeof fetch;
  const a = await fetchBundle("rel-1", "hash-1", opts(fetchImpl));
  const b = await fetchBundle("rel-9", "hash-1", opts(fetchImpl));
  assert.equal(a, b);
  assert.equal(calls.length, 1, "the second job with the same hash does not fetch");
  assert.equal(calls[0].url, "http://learning/internal/labs/releases/rel-1/bundle");
  assert.equal(calls[0].auth, "Bearer tok");
});

test("a failing fetch is retried a couple of times, then reported", async () => {
  let n = 0;
  const flaky = (async () => (++n < 3 ? new Response("", { status: 503 }) : envelope(programBundle))) as unknown as typeof fetch;
  assert.equal((await fetchBundle("rel-1", "hash-1", opts(flaky))).releaseId, "rel-1");
  assert.equal(n, 3);
  clearBundleCache();
  n = -10;
  await assert.rejects(fetchBundle("rel-1", "hash-1", opts((async () => { n++; throw new Error("ECONNREFUSED"); }) as unknown as typeof fetch)), /ECONNREFUSED/);
  assert.equal(n, -7);
});

test("a 404 is final and is not retried", async () => {
  let n = 0;
  await assert.rejects(fetchBundle("rel-x", "hash-x", opts((async () => { n++; return new Response("", { status: 404 }); }) as unknown as typeof fetch)), /404/);
  assert.equal(n, 1);
});

test("a bundle whose hash differs from the job's is refused", async () => {
  await assert.rejects(fetchBundle("rel-1", "other-hash", opts((async () => envelope(programBundle)) as unknown as typeof fetch)), /content hash/);
});

test("jobs that arrive together for one release share one fetch", async () => {
  let n = 0;
  const slow = (async () => { n++; await new Promise((r) => setTimeout(r, 20)); return envelope(programBundle); }) as unknown as typeof fetch;
  const [a, b] = await Promise.all([fetchBundle("rel-1", "hash-1", opts(slow)), fetchBundle("rel-1", "hash-1", opts(slow))]);
  assert.equal(a, b);
  assert.equal(n, 1);
});

test("the service token is a client-credentials grant against AUTH_TOKEN_URI", async () => {
  const realFetch = globalThis.fetch;
  const seen: { url: string; body: string }[] = [];
  globalThis.fetch = (async (url: string, init: RequestInit) => {
    seen.push({ url, body: String(init.body) });
    return new Response(JSON.stringify({ access_token: "svc-token", expires_in: 300 }), { status: 200 });
  }) as unknown as typeof fetch;
  try {
    let auth = "";
    const fetchImpl = (async (_url: string, init: RequestInit) => {
      auth = (init.headers as Record<string, string>).authorization;
      return envelope(programBundle);
    }) as unknown as typeof fetch;
    await fetchBundle("rel-7", "hash-1", { fetchImpl, sleep: async () => {}, baseUrl: "http://learning" });
    assert.equal(auth, "Bearer svc-token");
    assert.equal(seen.length, 1);
    assert.equal(seen[0].url, config.auth.tokenUri);
    const form = new URLSearchParams(seen[0].body);
    assert.equal(form.get("grant_type"), "client_credentials");
    assert.equal(form.get("client_id"), config.auth.clientId);
    assert.equal(form.get("audience"), "cinx-learning-internal");
  } finally {
    globalThis.fetch = realFetch;
  }
});
