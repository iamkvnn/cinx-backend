import assert from "node:assert/strict";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { after, test } from "node:test";
import { archiveHandler, archiveName } from "../src/archive.ts";
import { signTicket } from "../src/ticket.ts";
import { FakeMachine } from "./lab-fixtures.ts";

const SECRET = "archive-secret";
const TAR = "fake-tar-bytes";
const machine = new FakeMachine("m", (req) => (req.cmd.includes("tar") ? { stdout: TAR } : undefined));
let live = true;
const touched: string[] = [];
const sessions = {
  view: (id: string) => (live && id === "sess-1" ? { machine, workDir: "/home/learner/lab", profile: "STANDARD" as const, purpose: "LEARN" as const, previewPorts: [], expiresAt: "x" } : null),
  touch: (id: string) => void touched.push(id),
};
let maxBytes = 1024;
// one handler, as the runner has: its nonces outlive a request; the size limit is read on each download
const handle = archiveHandler({ sessions, secret: SECRET, get maxBytes() { return maxBytes; }, log: () => undefined });
const server: Server = createServer((req, res) => {
  if (!handle(req, res)) res.writeHead(404).end();
});
await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
const port = (server.address() as AddressInfo).port;
after(() => server.close());

const ticket = (over: object = {}) => signTicket(SECRET, { sid: "sess-1", uid: "u", p: "archive", exp: Math.floor(Date.now() / 1000) + 60, n: Math.random().toString(36), ...over } as never);
const get = async (path: string) => {
  const res = await fetch(`http://127.0.0.1:${port}${path}`);
  return { status: res.status, headers: res.headers, body: await res.text() };
};

test("the archive's name is the work dir's, safe for a header", () => {
  assert.equal(archiveName("/home/learner/lab"), "lab.tar.gz");
  assert.equal(archiveName("/home/learner/my app"), "my_app.tar.gz");
});

test("a good ticket downloads the work dir, built as the learner with tar, and counts as activity", async () => {
  const r = await get(`/lab-sessions/sess-1/archive?ticket=${ticket()}`);
  assert.equal(r.status, 200);
  assert.equal(r.body, TAR);
  assert.equal(r.headers.get("content-disposition"), 'attachment; filename="lab.tar.gz"');
  const exec = machine.execs.at(-1)!;
  assert.equal(exec.user, "learner");
  assert.deepEqual(exec.cmd.slice(2), ["tar", "-czf", "-", "--ignore-failed-read", "-C", "/home/learner/lab", "."]);
  assert.ok(touched.includes("sess-1"));
});

test("a socket or preview ticket, a used one or another session's is a bare 401", async () => {
  const once = ticket();
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${once}`)).status, 200);
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${once}`)).status, 401);
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${ticket({ p: "preview" })}`)).status, 401);
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${ticket({ sid: "other" })}`)).status, 401);
  assert.equal((await get(`/lab-sessions/sess-1/archive`)).status, 401);
});

test("an archive over the limit is a 413, and a session that is not running a 409", async () => {
  maxBytes = 4;
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${ticket()}`)).status, 413);
  maxBytes = 1024;
  live = false;
  assert.equal((await get(`/lab-sessions/sess-1/archive?ticket=${ticket()}`)).status, 409);
  live = true;
});
