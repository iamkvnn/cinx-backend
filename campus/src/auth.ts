import { createRemoteJWKSet, jwtVerify, type JWTPayload, type JWTVerifyGetKey } from "jose";
import { config } from "./config.js";
import { profileNameOf } from "./internal.js";

export interface Principal {
  userId: string;
  name: string;
  roles: string[];
}

const jwks = createRemoteJWKSet(new URL(config.auth.jwks), { cacheMaxAge: 5 * 60_000 });

type AuthClaims = JWTPayload & {
  name?: string;
  sid?: string;
  client_id?: string;
  roles?: string[];
};

/**
 * Verifies an access token from the auth service the way the Java resource servers do: signature, `typ: at+jwt`,
 * issuer and audience. Only a user token (one with `sid`) is accepted. `getKey` is for tests; production uses the JWKS.
 */
export async function verifyToken(token: string | undefined, getKey: JWTVerifyGetKey = jwks): Promise<Principal> {
  if (!token) throw new Error("missing bearer token");
  const { payload } = await jwtVerify<AuthClaims>(token, getKey, {
    issuer: config.auth.issuer,
    audience: config.auth.audience,
    typ: "at+jwt",
    algorithms: ["RS256"],
  });
  if (!payload.sub) throw new Error("token has no subject");
  if (!payload.sid) throw new Error("not a user token");
  // the profile keeps the name the rest of the web shows; the token's name is the fallback
  const name = (await profileNameOf(payload.sub)) ?? (payload.name ?? "").trim();
  return {
    userId: payload.sub,
    name: name.slice(0, 24) || "Học viên",
    roles: Array.isArray(payload.roles) ? payload.roles : [],
  };
}
