import { ServerError } from "@colyseus/core";

/**
 * Why a zone or club turns someone away at the door: the key is the ServerError's message, stable for clients to word,
 * and the code stays the HTTP-like status the matchmaker answers with.
 */
export const REFUSALS = {
  unauthorized: 401,
  "bad-request": 400,
  "not-found": 404,
  removed: 403,
  banned: 403,
  "no-course": 403,
  private: 403,
  "no-plan": 403,
  full: 409,
  busy: 409,
} as const;
export type Refusal = keyof typeof REFUSALS;

export const refuse = (reason: Refusal) => new ServerError(REFUSALS[reason], reason);

/** Why the host sent someone out of a room; the close reason that goes with `REMOVED_CLOSE`. */
export type Removal = "removed" | "banned";

/** The socket close code for someone the host removed or banned (Colyseus keeps 4000–4010 for itself). */
export const REMOVED_CLOSE = 4403;
