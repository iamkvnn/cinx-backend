import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPair, SignJWT } from "jose";
import { verifyToken } from "../src/auth.js";
import { config } from "../src/config.js";

const { publicKey, privateKey } = await generateKeyPair("RS256");
const getKey = async () => publicKey;

function sign(claims: Record<string, unknown>, typ = "at+jwt") {
  return new SignJWT({ client_id: "web", name: "An", roles: ["LEARNER", "INSTRUCTOR"], ...claims })
    .setProtectedHeader({ alg: "RS256", typ, kid: "k1" })
    .setIssuer(config.auth.issuer)
    .setAudience(config.auth.audience)
    .setIssuedAt()
    .setExpirationTime("5m")
    .sign(privateKey);
}

test("TC-CMP-01-01 a user token yields the principal, with roles from the roles claim", async () => {
  const who = await verifyToken(await sign({ sub: "u1", sid: "s1" }), getKey);
  assert.equal(who.userId, "u1");
  assert.deepEqual(who.roles, ["LEARNER", "INSTRUCTOR"]);
});

test("a service token (sub == client_id, no sid) is refused", async () => {
  const token = await sign({ sub: "cinx-learning-service", client_id: "cinx-learning-service" });
  await assert.rejects(verifyToken(token, getKey), /not a user token/);
});

test("a token whose typ is not at+jwt is refused", async () => {
  await assert.rejects(verifyToken(await sign({ sub: "u1", sid: "s1" }, "JWT"), getKey));
});
