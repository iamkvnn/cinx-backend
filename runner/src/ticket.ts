import { createHmac, timingSafeEqual } from "node:crypto";

/** Socket and preview tickets, signed by learning (contracts/labs/cinx-lab-session-socket.md): base64url(payload) "." base64url(HMAC-SHA256). */
export type TicketKind = "socket" | "preview" | "archive";

export interface TicketPayload {
  sid: string;
  uid: string;
  p: TicketKind;
  /** Epoch seconds. */
  exp: number;
  n: string;
  /** A preview ticket's port; absent on tickets from before phase E, which mean the lab's first port. */
  port?: number;
}

const MAX_TICKET_CHARS = 2048;
const b64 = (data: Buffer | string) => Buffer.from(data).toString("base64url");

const sign = (secret: string, payload: string) => createHmac("sha256", secret).update(payload).digest();

/** Signs a ticket the way learning does; the runner itself only verifies, tests and the Docker test sign. */
export function signTicket(secret: string, payload: TicketPayload): string {
  const body = b64(JSON.stringify(payload));
  return `${body}.${b64(sign(secret, body))}`;
}

/** Why a ticket was refused; the HTTP answer is a bare 401 whatever the reason. */
export class TicketRefused extends Error {}

/**
 * The payload of a ticket that is signed with the secret, of the wanted kind, for the wanted session and not expired.
 * Throws TicketRefused otherwise. An empty secret refuses everything.
 */
export function verifyTicket(token: string | null | undefined, secret: string, want: { kind: TicketKind; sessionId: string; nowMs?: number }): TicketPayload {
  if (!secret) throw new TicketRefused("no ticket secret is configured");
  if (!token || token.length > MAX_TICKET_CHARS) throw new TicketRefused("no ticket");
  const parts = token.split(".");
  if (parts.length !== 2 || !parts[0] || !parts[1]) throw new TicketRefused("malformed ticket");
  const given = Buffer.from(parts[1], "base64url");
  const expected = sign(secret, parts[0]);
  if (given.length !== expected.length || !timingSafeEqual(given, expected)) throw new TicketRefused("bad signature");
  let payload: TicketPayload;
  try {
    payload = JSON.parse(Buffer.from(parts[0], "base64url").toString("utf8")) as TicketPayload;
  } catch {
    throw new TicketRefused("payload is not JSON");
  }
  if (typeof payload !== "object" || payload === null) throw new TicketRefused("payload is not an object");
  if (typeof payload.sid !== "string" || typeof payload.uid !== "string" || typeof payload.n !== "string" || typeof payload.exp !== "number") {
    throw new TicketRefused("payload is incomplete");
  }
  if (payload.port !== undefined && !(Number.isInteger(payload.port) && payload.port >= 1 && payload.port <= 65535)) throw new TicketRefused("bad port");
  if (payload.p !== want.kind) throw new TicketRefused("wrong kind");
  if (payload.sid !== want.sessionId) throw new TicketRefused("wrong session");
  if (payload.exp * 1000 <= (want.nowMs ?? Date.now())) throw new TicketRefused("expired");
  return payload;
}

/** Nonces of the socket tickets already accepted, kept until the ticket would have expired: a ticket opens one socket. */
export class NonceStore {
  private readonly seen = new Map<string, number>();

  /** True the first time a nonce is offered, false afterwards. */
  use(nonce: string, expSeconds: number, nowMs = Date.now()): boolean {
    for (const [n, exp] of this.seen) if (exp * 1000 <= nowMs) this.seen.delete(n);
    if (this.seen.has(nonce)) return false;
    this.seen.set(nonce, expSeconds);
    return true;
  }

  get size() {
    return this.seen.size;
  }
}
