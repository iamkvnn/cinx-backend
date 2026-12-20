import assert from "node:assert/strict";
import { test } from "node:test";
import { CloseCode, ServerError } from "@colyseus/core";
import { REFUSALS, refuse, REMOVED_CLOSE, type Refusal } from "../src/rooms/access.ts";

test("a refusal keeps its HTTP-like status and carries its key as the message", () => {
  const e = refuse("no-course");
  assert.ok(e instanceof ServerError);
  assert.equal(e.code, 403);
  assert.equal(e.message, "no-course");
  assert.equal(refuse("full").code, 409);
  assert.equal(refuse("not-found").code, 404);
  assert.equal(refuse("unauthorized").code, 401);
});

test("every refusal key is a lowercase word a client can switch on", () => {
  for (const [key, status] of Object.entries(REFUSALS) as [Refusal, number][]) {
    assert.match(key, /^[a-z]+(-[a-z]+)*$/);
    assert.ok(status >= 400 && status < 500, key);
  }
});

test("TC-CMP-10-02 the removal close code is private and not one Colyseus uses", () => {
  assert.ok(REMOVED_CLOSE >= 4000 && REMOVED_CLOSE <= 4999);
  assert.ok(!(Object.values(CloseCode) as number[]).includes(REMOVED_CLOSE));
});
