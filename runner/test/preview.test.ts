import assert from "node:assert/strict";
import { createServer, request, type IncomingMessage, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { after, test } from "node:test";
import { downstreamHeaders, handlePreview, previewTarget, upstreamHeaders } from "../src/preview.ts";
import { signTicket } from "../src/ticket.ts";
import { FakeMachine } from "./lab-fixtures.ts";

const SECRET = "preview-secret";
const ticket = (over: object = {}) => signTicket(SECRET, { sid: "sess-1", uid: "u", p: "preview", exp: Math.floor(Date.now() / 1000) + 600, n: "p", ...over } as never);

test("a preview URL names the session, the ticket and the path; the query goes along", () => {
  assert.deepEqual(previewTarget("/preview/sess-1/TKT/", undefined), { sessionId: "sess-1", ticket: "TKT", path: "/" });
  assert.deepEqual(previewTarget("/preview/sess-1/TKT/app/main.js?v=2&x=1", undefined), { sessionId: "sess-1", ticket: "TKT", path: "/app/main.js?v=2&x=1" });
  assert.deepEqual(previewTarget("/preview/sess-1/TKT", undefined), { sessionId: "sess-1", ticket: "TKT", path: "/" });
});

test("a root-relative path with a Referer that names a preview page goes to that session; without one it is nothing", () => {
  const referer = "http://localhost:8094/preview/sess-1/TKT/index.html";
  assert.deepEqual(previewTarget("/app.js?x=1", referer), { sessionId: "sess-1", ticket: "TKT", path: "/app.js?x=1" });
  assert.equal(previewTarget("/app.js", undefined), null);
  assert.equal(previewTarget("/app.js", "http://localhost:3000/somewhere"), null);
  assert.equal(previewTarget("/app.js", "not a url"), null);
  assert.equal(previewTarget("/health", undefined), null);
});

test("headers: hop-by-hop ones go, Host names the machine, the page may be framed and sandboxed, HTML sends a full Referer", () => {
  const up = upstreamHeaders({ host: "localhost:8094", connection: "keep-alive", upgrade: "websocket", accept: "text/html", cookie: "a=b" }, "172.30.0.5:8080");
  assert.deepEqual(up, { accept: "text/html", cookie: "a=b", host: "172.30.0.5:8080" });
  const down = downstreamHeaders({ "content-type": "text/html; charset=utf-8", "x-frame-options": "DENY", connection: "close", "content-security-policy": "default-src 'self'" });
  assert.equal(down["x-frame-options"], undefined);
  assert.equal(down.connection, undefined);
  assert.equal(down["referrer-policy"], "unsafe-url");
  assert.equal(down["access-control-allow-origin"], "*");
  assert.deepEqual(down["content-security-policy"], ["sandbox allow-scripts allow-forms allow-popups allow-modals allow-downloads", "default-src 'self'"]);
  assert.equal(downstreamHeaders({ "content-type": "application/json" })["referrer-policy"], undefined);
});

// the "machine": a plain HTTP app, reached directly (via: "network")
const app: Server = createServer((req, res) => {
  if (req.url === "/" || req.url === "/index.html") return void res.writeHead(200, { "content-type": "text/html", "x-frame-options": "DENY" }).end('<script src="/app.js"></script>');
  if (req.url === "/app.js") return void res.writeHead(200, { "content-type": "text/javascript" }).end("console.log(1)");
  if (req.url === "/echo") {
    const chunks: Buffer[] = [];
    return void req.on("data", (c) => chunks.push(c)).on("end", () => res.writeHead(200).end(`${req.method} ${req.headers.host} ${Buffer.concat(chunks)}`));
  }
  res.writeHead(404).end("nope");
});
await new Promise<void>((r) => app.listen(0, "127.0.0.1", r));
const appPort = (app.address() as AddressInfo).port;

const machine = new FakeMachine("m");
machine.ip = "127.0.0.1";
let previewPorts: number[] = [appPort];
let live = true;
const front: Server = createServer((req, res) => {
  const sessions = { view: (id: string) => (live && id === "sess-1" ? { machine, workDir: "/home/learner/lab", profile: "ROOT" as const, purpose: "LEARN" as const, previewPorts, expiresAt: "x" } : null) };
  if (!handlePreview(req, res, { sessions, secret: SECRET, via: "network", proxyHost: "127.0.0.1", proxyPort: 1, log: () => undefined })) res.writeHead(404).end();
});
await new Promise<void>((r) => front.listen(0, "127.0.0.1", r));
const frontPort = (front.address() as AddressInfo).port;
after(() => {
  app.close();
  front.close();
});

function get(path: string, headers: Record<string, string> = {}, method = "GET", body?: string) {
  return new Promise<{ status: number; headers: IncomingMessage["headers"]; body: string }>((resolve, reject) => {
    const req = request({ host: "127.0.0.1", port: frontPort, path, method, headers }, (res) => {
      const chunks: Buffer[] = [];
      res.on("data", (c) => chunks.push(c)).on("end", () => resolve({ status: res.statusCode!, headers: res.headers, body: Buffer.concat(chunks).toString() }));
    });
    req.on("error", reject);
    req.end(body);
  });
}

test("the page is forwarded to the machine's preview port, framable, with a full Referer policy", async () => {
  const res = await get(`/preview/sess-1/${ticket()}/`);
  assert.equal(res.status, 200);
  assert.equal(res.body, '<script src="/app.js"></script>');
  assert.equal(res.headers["referrer-policy"], "unsafe-url");
  assert.equal(res.headers["x-frame-options"], undefined);
  assert.equal(res.headers["access-control-allow-origin"], "*");
});

test("a root-relative asset whose Referer is the preview page is forwarded to the same session", async () => {
  const t = ticket();
  const res = await get("/app.js", { referer: `http://localhost:8094/preview/sess-1/${t}/` });
  assert.equal(res.status, 200);
  assert.equal(res.body, "console.log(1)");
  assert.equal((await get("/app.js")).status, 404, "no preview Referer, no preview");
});

test("other methods and bodies pass through, with Host set to the machine", async () => {
  const res = await get(`/preview/sess-1/${ticket()}/echo`, { "content-type": "text/plain" }, "POST", "hello");
  assert.equal(res.body, `POST 127.0.0.1:${appPort} hello`);
});

test("a bare ticket path gets its trailing slash; OPTIONS is answered for CORS", async () => {
  const t = ticket();
  const redirect = await get(`/preview/sess-1/${t}?a=1`);
  assert.equal(redirect.status, 308);
  assert.equal(redirect.headers.location, `/preview/sess-1/${t}/?a=1`);
  const pre = await get(`/preview/sess-1/${t}/echo`, { "access-control-request-headers": "x-custom" }, "OPTIONS");
  assert.equal(pre.status, 204);
  assert.equal(pre.headers["access-control-allow-headers"], "x-custom");
});

test("a bad, expired, wrong-kind or other-session ticket is a bare 401; nothing reaches the machine", async () => {
  for (const t of ["garbage", ticket({ p: "socket" }), ticket({ exp: Math.floor(Date.now() / 1000) - 5 }), ticket({ sid: "sess-2" }), signTicket("other", { sid: "sess-1", uid: "u", p: "preview", exp: Math.floor(Date.now() / 1000) + 600, n: "x" })]) {
    const res = await get(`/preview/sess-1/${t}/`);
    assert.equal(res.status, 401);
    assert.equal(res.body, "");
  }
  assert.equal((await get("/app.js", { referer: "http://x/preview/sess-1/garbage/" })).status, 401);
});

test("a session that ended, or a lab with no preview port, is a 404", async () => {
  const t = ticket();
  previewPorts = [];
  assert.equal((await get(`/preview/sess-1/${t}/`)).status, 404);
  previewPorts = [appPort];
  live = false;
  assert.equal((await get(`/preview/sess-1/${t}/`)).status, 404);
  live = true;
});

test("a machine that does not answer is a 502, not a hang", async () => {
  previewPorts = [1];
  assert.equal((await get(`/preview/sess-1/${ticket()}/`)).status, 502);
  previewPorts = [appPort];
});

test("a ticket reaches only its own port, and only one the lab names; one without a port means the first", async () => {
  const other = createServer((_q, r) => r.end("other app"));
  await new Promise<void>((r) => other.listen(0, "127.0.0.1", r));
  const otherPort = (other.address() as AddressInfo).port;
  previewPorts = [appPort, otherPort];
  try {
    assert.equal((await get(`/preview/sess-1/${ticket({ port: otherPort })}/`)).body, "other app");
    assert.equal((await get(`/preview/sess-1/${ticket()}/`)).status, 200);
    assert.notEqual((await get(`/preview/sess-1/${ticket()}/`)).body, "other app");
    assert.equal((await get(`/preview/sess-1/${ticket({ port: 9 })}/`)).status, 404);
    assert.equal((await get(`/preview/sess-1/${ticket({ port: 70000 })}/`)).status, 401);
  } finally {
    previewPorts = [appPort];
    other.close();
  }
});
