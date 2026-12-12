import assert from "node:assert/strict";
import { test } from "node:test";
import { createServiceToken } from "@cinx/service-token";

function tokens(expiresIn = 300) {
  let calls = 0;
  const fetchImpl = (async () => {
    calls += 1;
    await new Promise((r) => setTimeout(r, 5));
    return new Response(JSON.stringify({ access_token: `t${calls}`, expires_in: expiresIn }), { status: 200 });
  }) as typeof fetch;
  let clock = 1_000_000;
  const token = createServiceToken({ tokenUri: "http://auth/oauth/token", clientId: "c", clientSecret: "s", audience: "cinx-learning-internal", fetchImpl, now: () => clock });
  return { token, calls: () => calls, advance: (ms: number) => (clock += ms) };
}

test("callers that arrive together share one token request", async () => {
  const { token, calls } = tokens();
  const got = await Promise.all([token.get(), token.get(), token.get()]);
  assert.deepEqual(got, ["t1", "t1", "t1"]);
  assert.equal(calls(), 1);
});

test("the token is reused until shortly before it expires, then renewed", async () => {
  const { token, calls, advance } = tokens(300);
  await token.get();
  advance(200_000);
  assert.equal(await token.get(), "t1");
  advance(80_000);
  assert.equal(await token.get(), "t2");
  assert.equal(calls(), 2);
});

test("a dropped token is fetched again", async () => {
  const { token, calls } = tokens();
  await token.get();
  token.drop();
  assert.equal(await token.get(), "t2");
  assert.equal(calls(), 2);
});
