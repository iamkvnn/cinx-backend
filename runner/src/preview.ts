import { request, type IncomingHttpHeaders, type IncomingMessage, type ServerResponse } from "node:http";
import type { SessionService } from "./session.js";
import { TicketRefused, verifyTicket } from "./ticket.js";

/** The web preview (contracts/labs/cinx-lab-session-socket.md): the runner's own origin forwards `/preview/{session}/{ticket}/…` to the lab's port in the machine. */

const PREVIEW_PATH = /^\/preview\/([^/]+)\/([^/]+)(\/.*)?$/;
const HOP_BY_HOP = new Set(["connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "proxy-connection", "te", "trailer", "transfer-encoding", "upgrade", "host"]);
const SANDBOX_CSP = "sandbox allow-scripts allow-forms allow-popups allow-modals allow-downloads";

export interface PreviewDeps {
  sessions: Pick<SessionService, "view">;
  secret: string;
  /** `network`: straight to the machine's address; `proxy`: through the lab proxy's runner port (3129) at `proxyHost:proxyPort`. */
  via: "network" | "proxy";
  proxyHost: string;
  proxyPort: number;
  log: (message: string) => void;
}

export interface PreviewTarget {
  sessionId: string;
  ticket: string;
  /** Path and query to ask the machine for. */
  path: string;
}

/**
 * Where a request goes: a `/preview/{session}/{ticket}/…` path, or a root-relative path (`/app.js`) whose Referer names a
 * preview page. Null when it is neither.
 */
export function previewTarget(url: string, referer: string | undefined): PreviewTarget | null {
  const [pathname, ...q] = url.split("?");
  const query = q.length ? `?${q.join("?")}` : "";
  const own = PREVIEW_PATH.exec(pathname);
  if (own) return { sessionId: decodeURIComponent(own[1]), ticket: own[2], path: `${own[3] ?? "/"}${query}` };
  if (!referer) return null;
  try {
    const from = PREVIEW_PATH.exec(new URL(referer).pathname);
    return from ? { sessionId: decodeURIComponent(from[1]), ticket: from[2], path: url } : null;
  } catch {
    return null;
  }
}

/** Request headers for the machine: without hop-by-hop headers, Host set to the machine, and nothing that names the runner. */
export function upstreamHeaders(headers: IncomingHttpHeaders, host: string): IncomingHttpHeaders {
  const out: IncomingHttpHeaders = {};
  for (const [name, value] of Object.entries(headers)) if (!HOP_BY_HOP.has(name) && value !== undefined) out[name] = value;
  out.host = host;
  return out;
}

/** Response headers for the browser: the page may be framed, answers CORS from its opaque origin, and HTML sends a full Referer. */
export function downstreamHeaders(headers: IncomingHttpHeaders): IncomingHttpHeaders {
  const out: IncomingHttpHeaders = {};
  for (const [name, value] of Object.entries(headers)) if (!HOP_BY_HOP.has(name) && name !== "x-frame-options" && value !== undefined) out[name] = value;
  const csp = out["content-security-policy"];
  out["content-security-policy"] = [SANDBOX_CSP, ...(csp ? [csp].flat() : [])] as unknown as string;
  out["access-control-allow-origin"] = "*";
  if (String(out["content-type"] ?? "").toLowerCase().includes("text/html")) out["referrer-policy"] = "unsafe-url";
  return out;
}

const bare = (res: ServerResponse, status: number) => void res.writeHead(status, { "content-length": 0 }).end();

/** Serves a preview request. Returns false when the request is not one, so the caller can answer 404. */
export function handlePreview(req: IncomingMessage, res: ServerResponse, deps: PreviewDeps): boolean {
  const target = previewTarget(req.url ?? "", req.headers.referer);
  if (!target) return false;
  const bareTicketPath = /^\/preview\/[^/]+\/[^/?]+(\?.*)?$/.test(req.url ?? "");
  let port: number | undefined;
  try {
    port = verifyTicket(target.ticket, deps.secret, { kind: "preview", sessionId: target.sessionId }).port;
  } catch (err) {
    if (!(err instanceof TicketRefused)) deps.log(`preview ticket check failed: ${(err as Error)?.message ?? err}`);
    bare(res, 401);
    return true;
  }
  if (bareTicketPath) {
    // the page's relative links need the trailing slash
    const [path, ...q] = (req.url ?? "").split("?");
    res.writeHead(308, { location: `${path}/${q.length ? `?${q.join("?")}` : ""}` }).end();
    return true;
  }
  if (req.method === "OPTIONS") {
    res
      .writeHead(204, {
        "access-control-allow-origin": "*",
        "access-control-allow-methods": "GET, HEAD, POST, PUT, PATCH, DELETE",
        "access-control-allow-headers": String(req.headers["access-control-request-headers"] ?? "*"),
        "access-control-max-age": "600",
      })
      .end();
    return true;
  }
  const view = deps.sessions.view(target.sessionId);
  // a ticket reaches only its own port, and only one the lab names
  const wanted = port ?? view?.previewPorts[0];
  if (!view || wanted === undefined || !view.previewPorts.includes(wanted)) {
    bare(res, 404);
    return true;
  }
  void forward(req, res, deps, view.machine, wanted, target.path);
  return true;
}

async function forward(req: IncomingMessage, res: ServerResponse, deps: PreviewDeps, machine: { address(): Promise<string | null> }, port: number, path: string) {
  const fail = (status: number) => (res.headersSent ? res.destroy() : bare(res, status));
  try {
    const address = await machine.address();
    if (!address) return fail(502);
    const host = `${address}:${port}`;
    const options =
      deps.via === "network"
        ? { host: address, port, path }
        : { host: deps.proxyHost, port: deps.proxyPort, path: `http://${host}${path}` };
    const up = request({ ...options, method: req.method, headers: upstreamHeaders(req.headers, host) }, (ures) => {
      res.writeHead(ures.statusCode ?? 502, downstreamHeaders(ures.headers) as Record<string, string>);
      ures.pipe(res);
    });
    up.setTimeout(30_000, () => up.destroy(new Error("the machine did not answer in 30 seconds")));
    up.on("error", () => fail(502));
    res.on("close", () => up.destroy());
    req.pipe(up);
  } catch {
    fail(400);
  }
}
