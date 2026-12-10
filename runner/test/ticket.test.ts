import assert from "node:assert/strict";
import { test } from "node:test";
import { NonceStore, signTicket, TicketRefused, verifyTicket, type TicketPayload } from "../src/ticket.ts";

const SECRET = "shared-secret";
const NOW = 1_800_000_000_000;
const payload = (over: Partial<TicketPayload> = {}): TicketPayload => ({ sid: "sess-1", uid: "user-1", p: "socket", exp: NOW / 1000 + 60, n: "nonce-1", ...over });
const verify = (token: string, over: { kind?: "socket" | "preview"; sessionId?: string; secret?: string; nowMs?: number } = {}) =>
  verifyTicket(token, over.secret ?? SECRET, { kind: over.kind ?? "socket", sessionId: over.sessionId ?? "sess-1", nowMs: over.nowMs ?? NOW });

test("a ticket signed with the shared secret verifies and returns its payload", () => {
  const got = verify(signTicket(SECRET, payload()));
  assert.equal(got.sid, "sess-1");
  assert.equal(got.uid, "user-1");
});

test("the wire format is base64url(payload) '.' base64url(HMAC-SHA256), as the contract says", () => {
  const token = signTicket(SECRET, payload());
  const [body, sig] = token.split(".");
  assert.deepEqual(JSON.parse(Buffer.from(body, "base64url").toString()), payload());
  assert.ok(!token.includes("=") && !token.includes("+") && !token.includes("/"));
  assert.equal(Buffer.from(sig, "base64url").length, 32);
});

test("a wrong secret, a tampered payload or a tampered signature is refused", () => {
  const token = signTicket(SECRET, payload());
  assert.throws(() => verify(token, { secret: "other" }), TicketRefused);
  const [body, sig] = token.split(".");
  const forged = Buffer.from(JSON.stringify(payload({ sid: "sess-2" }))).toString("base64url");
  assert.throws(() => verify(`${forged}.${sig}`, { sessionId: "sess-2" }), /bad signature/);
  assert.throws(() => verify(`${body}.${sig.slice(0, -2)}AA`), /bad signature/);
});

test("a ticket of the other kind or for another session is refused", () => {
  const preview = signTicket(SECRET, payload({ p: "preview" }));
  assert.throws(() => verify(preview), /wrong kind/);
  assert.equal(verify(preview, { kind: "preview" }).p, "preview");
  assert.throws(() => verify(signTicket(SECRET, payload()), { sessionId: "sess-9" }), /wrong session/);
});

test("an expired ticket is refused, the second it expires included", () => {
  const token = signTicket(SECRET, payload());
  assert.doesNotThrow(() => verify(token, { nowMs: NOW + 59_000 }));
  assert.throws(() => verify(token, { nowMs: NOW + 60_000 }), /expired/);
});

test("garbage, an empty token and an empty secret are refused", () => {
  for (const bad of ["", "abc", "a.b.c", ".", "a.", ".b", "x".repeat(5000)]) assert.throws(() => verify(bad), TicketRefused);
  assert.throws(() => verifyTicket(null, SECRET, { kind: "socket", sessionId: "sess-1" }), TicketRefused);
  assert.throws(() => verify(signTicket("", payload()), { secret: "" }), /no ticket secret/);
  const notJson = Buffer.from("not json").toString("base64url");
  const sig = signTicket(SECRET, payload()).split(".")[1];
  assert.throws(() => verify(`${notJson}.${sig}`), TicketRefused);
});

test("a payload with a missing or mistyped field is refused even when signed", () => {
  for (const bad of [{ sid: "s", p: "socket", exp: NOW, n: "n" }, { sid: "sess-1", uid: "u", p: "socket", exp: "soon", n: "n" }, { sid: "sess-1", uid: "u", p: "socket", exp: NOW }]) {
    assert.throws(() => verify(signTicket(SECRET, bad as unknown as TicketPayload)), TicketRefused);
  }
});

test("a socket ticket's nonce opens one socket: a second use is refused until the ticket would have expired", () => {
  const nonces = new NonceStore();
  const exp = NOW / 1000 + 60;
  assert.equal(nonces.use("n1", exp, NOW), true);
  assert.equal(nonces.use("n1", exp, NOW + 30_000), false);
  assert.equal(nonces.use("n2", exp, NOW + 30_000), true);
  // after expiry the entry is forgotten: the ticket itself would be refused as expired by then
  assert.equal(nonces.use("n3", exp + 100, NOW + 61_000), true);
  assert.equal(nonces.size, 1);
});

test("a preview ticket is not single use: verifying it twice works", () => {
  const token = signTicket(SECRET, payload({ p: "preview", n: "p1" }));
  assert.doesNotThrow(() => verify(token, { kind: "preview" }));
  assert.doesNotThrow(() => verify(token, { kind: "preview" }));
});
