import assert from "node:assert/strict";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { after, test } from "node:test";
import { WebSocket } from "ws";
import { fsReply, parseFrame, SocketHub } from "../src/socket.ts";
import type { EndReason } from "../src/session.ts";
import { signTicket } from "../src/ticket.ts";
import { envCatalog, FakeMachine, FakeTerminal, scriptOf } from "./lab-fixtures.ts";

const SECRET = "socket-secret";

test("browser frames are parsed against the contract; anything else is ignored", () => {
  assert.deepEqual(parseFrame('{"t":"in","d":"ls\\r"}'), { t: "in", term: 1, d: "ls\r" });
  assert.deepEqual(parseFrame('{"t":"in","term":3,"d":"ls"}'), { t: "in", term: 3, d: "ls" });
  assert.deepEqual(parseFrame('{"t":"resize","cols":120,"rows":32}'), { t: "resize", term: 1, cols: 120, rows: 32 });
  assert.deepEqual(parseFrame('{"t":"term.open","term":2,"cols":100,"rows":30}'), { t: "term.open", term: 2, cols: 100, rows: 30 });
  assert.deepEqual(parseFrame('{"t":"term.close","term":2}'), { t: "term.close", term: 2 });
  assert.deepEqual(parseFrame('{"t":"ping"}'), { t: "ping" });
  assert.deepEqual(parseFrame('{"t":"exec","id":"e1","script":"ls","label":"Script kiểm · 1"}'), { t: "exec", id: "e1", term: 1, script: "ls", label: "Script kiểm · 1" });
  assert.equal((parseFrame('{"t":"exec","id":"e1","script":"x","label":"a\\u001b[2Jb"}') as { label: string }).label, "a [2Jb");
  assert.equal(parseFrame('{"t":"exec","id":"e1","script":"x"}'), null);
  assert.equal(parseFrame('{"t":"exec","script":"x","label":"l"}'), null);
  assert.deepEqual(parseFrame('{"t":"fs","id":"1","op":"list","path":"/home/learner/lab"}'), { t: "fs", id: "1", req: { op: "list", path: "/home/learner/lab" } });
  assert.deepEqual(parseFrame('{"t":"fs","id":"2","op":"write","path":"/home/learner/a","content":"x"}'), { t: "fs", id: "2", req: { op: "write", path: "/home/learner/a", content: "x" } });
  assert.deepEqual(parseFrame('{"t":"fs","id":"3","op":"rename","path":"/home/learner/a","to":"/home/learner/b"}'), { t: "fs", id: "3", req: { op: "rename", path: "/home/learner/a", to: "/home/learner/b" } });
  for (const bad of ["", "nope", "[]", "null", '{"t":"in"}', '{"t":"in","d":5}', '{"t":"resize","cols":0,"rows":10}', '{"t":"resize","cols":10.5,"rows":10}', '{"t":"resize","cols":9999,"rows":10}', '{"t":"fs","op":"list","path":"/x"}', '{"t":"fs","id":"1","op":"chmod","path":"/x"}', '{"t":"fs","id":"1","op":"write","path":"/x"}', '{"t":"fs","id":"1","op":"rename","path":"/x"}', '{"t":"zip"}', '{"t":"in","term":0,"d":"x"}', '{"t":"in","term":"2","d":"x"}', '{"t":"term.open"}', '{"t":"term.close"}', JSON.stringify({ t: "in", d: "x".repeat(70_000) })]) {
    assert.equal(parseFrame(bad), null, bad.slice(0, 40));
  }
});

test("a file reply carries the request id and the result's fields", () => {
  assert.deepEqual(fsReply("7", { ok: true, content: "hi", writable: true }), { t: "fs", id: "7", ok: true, content: "hi", writable: true });
  assert.deepEqual(fsReply("8", { ok: false, error: "OUTSIDE" }), { t: "fs", id: "8", ok: false, error: "OUTSIDE" });
});

function rig(opts: { solveTimeoutSec?: number } = {}) {
  const machine = new FakeMachine("m", (req) => (req.cmd[6]?.startsWith("f=$1") && req.cmd[6].includes("cat --") ? { stdout: "w\nfile body" } : undefined));
  const activity: string[] = [];
  const ended: ((id: string, reason: EndReason) => void)[] = [];
  const live = new Set(["sess-1", "author-1"]);
  const gone = new Map<string, { reason: EndReason; expiresAt: string | null }>([["old", { reason: "IDLE", expiresAt: null }]]);
  const sessions = {
    view: (id: string) => (live.has(id) ? { machine, workDir: "/home/learner/lab", profile: "ROOT" as const, purpose: id === "author-1" ? ("AUTHOR" as const) : ("LEARN" as const), previewPorts: [], expiresAt: "2026-11-15T11:00:00.000Z" } : null),
    endedReason: (id: string) => gone.get(id) ?? null,
    touch: (id: string) => void activity.push(`touch:${id}`),
    socketOpened: (id: string) => void activity.push(`open:${id}`),
    socketClosed: (id: string) => void activity.push(`close:${id}`),
    onEnded: (cb: (id: string, reason: EndReason) => void) => void ended.push(cb),
  };
  const hub = new SocketHub({ sessions, catalog: { machine: { ...envCatalog.machine, maxTerminals: 3 }, scripts: { ...envCatalog.scripts, solveTimeoutSec: opts.solveTimeoutSec ?? envCatalog.scripts.solveTimeoutSec } }, secret: SECRET, log: () => undefined });
  const server: Server = createServer((_q, r) => r.writeHead(404).end());
  hub.attach(server);
  return { machine, activity, ended, live, hub, server };
}

const ticket = (over: object = {}) => signTicket(SECRET, { sid: "sess-1", uid: "u", p: "socket", exp: Math.floor(Date.now() / 1000) + 60, n: Math.random().toString(36), ...over } as never);

const clients: WebSocket[] = [];

async function connect(server: Server, path: string) {
  if (!server.listening) await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  const port = (server.address() as AddressInfo).port;
  const ws = new WebSocket(`ws://127.0.0.1:${port}${path}`);
  clients.push(ws);
  const frames: Record<string, unknown>[] = [];
  ws.on("message", (d) => frames.push(JSON.parse(d.toString())));
  const result = await new Promise<{ ws: WebSocket; status: number | null }>((resolve) => {
    ws.on("open", () => resolve({ ws, status: null }));
    ws.on("unexpected-response", (_req, res) => resolve({ ws, status: res.statusCode ?? 0 }));
    ws.on("error", () => resolve({ ws, status: -1 }));
  });
  return { ...result, frames };
}

const until = async (cond: () => boolean) => {
  for (let i = 0; i < 100 && !cond(); i++) await new Promise((r) => setTimeout(r, 10));
  assert.ok(cond(), "condition not met in time");
};

const servers: Server[] = [];
after(() => {
  clients.forEach((c) => c.terminate());
  servers.forEach((s) => s.close());
});

test("a bad or missing ticket is refused with a bare 401 before the upgrade", async () => {
  const r = rig();
  servers.push(r.server);
  for (const path of ["/lab-sessions/sess-1/socket", "/lab-sessions/sess-1/socket?ticket=garbage", `/lab-sessions/sess-1/socket?ticket=${ticket({ p: "preview" })}`, `/lab-sessions/sess-1/socket?ticket=${ticket({ sid: "other" })}`, `/lab-sessions/sess-1/socket?ticket=${ticket({ exp: Math.floor(Date.now() / 1000) - 1 })}`, `/lab-sessions/sess-1/socket?ticket=${signTicket("wrong", { sid: "sess-1", uid: "u", p: "socket", exp: Math.floor(Date.now() / 1000) + 60, n: "z" })}`]) {
    assert.equal((await connect(r.server, path)).status, 401, path);
  }
  assert.deepEqual(r.activity, []);
});

test("a good ticket opens the socket, which says READY, runs a shell as learner in the work dir and counts as an open socket", async () => {
  const r = rig();
  servers.push(r.server);
  const { ws, status, frames } = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${ticket()}`);
  assert.equal(status, null);
  await until(() => frames.length >= 1);
  assert.deepEqual(frames[0], { t: "session", status: "READY", expiresAt: "2026-11-15T11:00:00.000Z", endReason: null });
  await until(() => r.machine.terminals.length === 1);
  const term: FakeTerminal = r.machine.terminals[0];

  ws.send(JSON.stringify({ t: "in", d: "echo hi\r" }));
  ws.send(JSON.stringify({ t: "resize", cols: 100, rows: 30 }));
  await until(() => term.written.length === 1 && term.size !== null);
  assert.deepEqual(term.written, ["echo hi\r"]);
  assert.deepEqual(term.size, [100, 30]);
  term.emit("hi\r\n");
  await until(() => frames.some((f) => f.t === "out"));
  assert.deepEqual(frames.find((f) => f.t === "out"), { t: "out", term: 1, d: "hi\r\n" });
  term.exit();
  await until(() => frames.some((f) => f.t === "exit"));

  ws.send(JSON.stringify({ t: "fs", id: "a1", op: "read", path: "/home/learner/lab/x.txt" }));
  await until(() => frames.some((f) => f.t === "fs"));
  assert.deepEqual(frames.find((f) => f.t === "fs"), { t: "fs", id: "a1", ok: true, content: "file body", writable: true });
  ws.send(JSON.stringify({ t: "fs", id: "a2", op: "read", path: "/etc/passwd" }));
  await until(() => frames.filter((f) => f.t === "fs").length === 2);
  assert.deepEqual(frames.filter((f) => f.t === "fs")[1], { t: "fs", id: "a2", ok: false, error: "OUTSIDE" });

  assert.ok(r.activity.includes("open:sess-1"));
  assert.ok(r.activity.includes("touch:sess-1"), "typing counts as activity");
  ws.close();
  await until(() => r.activity.includes("close:sess-1") && term.closed);
});

test("a ticket opens one socket: the same ticket a second time is a 401", async () => {
  const r = rig();
  servers.push(r.server);
  const t = ticket();
  const first = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${t}`);
  assert.equal(first.status, null);
  assert.equal((await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${t}`)).status, 401);
  first.ws.close();
});

test("a session that is gone is a 404; one the runner remembers ending gets one ENDED frame and a close", async () => {
  const r = rig();
  servers.push(r.server);
  assert.equal((await connect(r.server, `/lab-sessions/nope/socket?ticket=${ticket({ sid: "nope" })}`)).status, 404);
  assert.equal((await connect(r.server, "/elsewhere")).status, 404);
  const { ws, frames } = await connect(r.server, `/lab-sessions/old/socket?ticket=${ticket({ sid: "old" })}`);
  await until(() => frames.length === 1);
  assert.deepEqual(frames[0], { t: "session", status: "ENDED", expiresAt: null, endReason: "IDLE" });
  await until(() => ws.readyState === WebSocket.CLOSED);
});

test("when the session ends the socket is told and closed", async () => {
  const r = rig();
  servers.push(r.server);
  const { ws, frames } = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${ticket()}`);
  await until(() => frames.length >= 1);
  for (const cb of r.ended) cb("sess-1", "EXPIRED");
  await until(() => frames.some((f) => f.status === "ENDED"));
  assert.equal(frames.find((f) => f.status === "ENDED")!.endReason, "EXPIRED");
  await until(() => ws.readyState === WebSocket.CLOSED);
});

test("a ping counts as activity; a binary or malformed frame does nothing", async () => {
  const r = rig();
  servers.push(r.server);
  const { ws, frames } = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${ticket()}`);
  await until(() => frames.length >= 1);
  ws.send(Buffer.from([1, 2, 3]));
  ws.send("not json");
  ws.send(JSON.stringify({ t: "ping" }));
  await until(() => r.activity.includes("touch:sess-1"));
  assert.equal(r.activity.filter((a) => a.startsWith("touch")).length, 1);
  ws.close();
});

const authorSocket = (r: ReturnType<typeof rig>) => connect(r.server, `/lab-sessions/author-1/socket?ticket=${ticket({ sid: "author-1" })}`);
const execFrame = (id: string, script = "echo hi", label = "Script kiểm · 1. Cài nginx") => JSON.stringify({ t: "exec", id, script, label });
const execReplies = (frames: Record<string, unknown>[]) => frames.filter((f) => f.t === "exec");
const outText = (frames: Record<string, unknown>[]) => frames.filter((f) => f.t === "out").map((f) => f.d).join("");

test("exec is refused on a learner's session and runs nothing", async () => {
  const r = rig();
  servers.push(r.server);
  const { ws, frames } = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${ticket()}`);
  await until(() => frames.length >= 1);
  ws.send(execFrame("x1"));
  await until(() => execReplies(frames).length === 1);
  assert.deepEqual(execReplies(frames)[0], { t: "exec", id: "x1", error: "FORBIDDEN" });
  assert.equal(outText(frames), "");
  assert.equal(r.machine.execs.filter((e) => scriptOf(e) !== null).length, 0);
  ws.close();
});

test("exec on an instructor's machine runs the script as root, shows it in the terminal and answers with the output's first 500 characters", async () => {
  const r = rig();
  servers.push(r.server);
  r.machine.handler = (req) => (scriptOf(req) === "echo hi" ? { exitCode: 3, stdout: `hi\n${"z".repeat(600)}`, elapsedMs: 412 } : undefined);
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("x1"));
  await until(() => execReplies(frames).length === 1);
  const reply = execReplies(frames)[0];
  assert.deepEqual(Object.keys(reply).sort(), ["exitCode", "id", "output", "t", "timeMs"]);
  assert.equal(reply.exitCode, 3);
  assert.equal(reply.timeMs, 412);
  assert.equal((reply.output as string).length, 500);
  assert.ok((reply.output as string).startsWith("hi\nzzz"));
  const call = r.machine.execs.find((e) => scriptOf(e) === "echo hi")!;
  assert.equal(call.user, "root");
  assert.equal(call.cwd, "/home/learner/lab");
  const out = outText(frames);
  assert.ok(out.includes("\x1b[1;35m▶ Script kiểm · 1. Cài nginx\x1b[0m\r\n"));
  assert.ok(out.indexOf("▶") < out.indexOf("hi\r\nzzz"), "header comes before the output, and its newlines are CRLF");
  assert.ok(out.endsWith("\x1b[31mexit 3 · 0.4s\x1b[0m\r\n"), out.slice(-60));
  assert.equal(r.machine.terminals[0]?.written.length ?? 0, 0, "nothing is typed into the shell");
  const touches = r.activity.filter((a) => a === "touch:author-1").length;
  assert.ok(touches >= 1, "exec counts as activity");

  r.machine.handler = () => ({ exitCode: 0, stdout: "fine" });
  ws.send(execFrame("x2", "true", "ok"));
  await until(() => execReplies(frames).length === 2);
  assert.equal(execReplies(frames)[1].exitCode, 0);
  assert.ok(outText(frames).includes("\x1b[32mexit 0 · 0.0s\x1b[0m\r\n"));
  ws.close();
});

test("exec streams: output reaches the terminal while the script runs, stdout and stderr as they come, CRLF even when a chunk splits one", async () => {
  const r = rig();
  servers.push(r.server);
  let release: () => void = () => undefined;
  const gate = new Promise<void>((res) => (release = res));
  r.machine.exec = async (req) => {
    req.onData!(Buffer.from("one\n"), "stdout");
    req.onData!(Buffer.from("err\r"), "stderr");
    req.onData!(Buffer.from("\ntwo"), "stdout");
    await gate;
    req.onData!(Buffer.from(" more\n"), "stdout");
    return { exitCode: 0, stdout: "", stderr: "", timedOut: false, elapsedMs: 2500 };
  };
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("s1"));
  await until(() => outText(frames).includes("two"));
  assert.equal(execReplies(frames).length, 0, "no reply yet: the script is still running");
  assert.ok(!outText(frames).includes("exit 0"), "no footer yet");
  assert.ok(outText(frames).endsWith("one\r\nerr\r\ntwo"), JSON.stringify(outText(frames)));
  release();
  await until(() => execReplies(frames).length === 1);
  const out = outText(frames);
  assert.ok(out.includes("two more\r\n\x1b[32mexit 0 · 2.5s\x1b[0m\r\n"), JSON.stringify(out));
  assert.deepEqual(execReplies(frames)[0], { t: "exec", id: "s1", exitCode: 0, timeMs: 2500, output: "one\nerr\r\ntwo more\n" });
  assert.ok(out.indexOf("▶") < out.indexOf("one"));
  ws.close();
});

test("exec keeps a multi-byte character whole when its bytes arrive in two chunks, and a footer starts on its own line", async () => {
  const r = rig();
  servers.push(r.server);
  r.machine.exec = async (req) => {
    const bytes = Buffer.from("xin chào ✓");
    req.onData!(bytes.subarray(0, bytes.length - 2), "stdout");
    req.onData!(bytes.subarray(bytes.length - 2), "stdout");
    return { exitCode: 1, stdout: "", stderr: "", timedOut: false, elapsedMs: 100 };
  };
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("u1"));
  await until(() => execReplies(frames).length === 1);
  assert.equal(execReplies(frames)[0].output, "xin chào ✓");
  assert.ok(outText(frames).includes("xin chào ✓\r\n\x1b[31mexit 1 · 0.1s\x1b[0m\r\n"), JSON.stringify(outText(frames)));
  ws.close();
});

test("exec streams only the first 256 KB to the terminal, says so, and still answers with the first 500 characters", async () => {
  const r = rig();
  servers.push(r.server);
  r.machine.exec = async (req) => {
    for (let i = 0; i < 40; i++) req.onData!(Buffer.from(`${"y".repeat(9999)}\n`), "stdout");
    return { exitCode: 0, stdout: "", stderr: "", timedOut: false, elapsedMs: 100 };
  };
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("big1"));
  await until(() => execReplies(frames).length === 1);
  const out = outText(frames);
  assert.ok(out.includes("output cut here"));
  assert.ok(out.length < 300 * 1024, `${out.length}`);
  assert.equal((execReplies(frames)[0].output as string).length, 500);
  assert.ok(out.endsWith("exit 0 · 0.1s\x1b[0m\r\n"));
  ws.close();
});

test("a second exec while one runs is BUSY, and a script over 32 KB is TOO_LARGE", async () => {
  const r = rig();
  servers.push(r.server);
  let release: () => void = () => undefined;
  const gate = new Promise<void>((res) => (release = res));
  const exec = r.machine.exec.bind(r.machine);
  r.machine.exec = async (req) => {
    if (scriptOf(req) === "sleep") await gate;
    return exec(req);
  };
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("big", "x".repeat(32 * 1024 + 1)));
  await until(() => execReplies(frames).length === 1);
  assert.deepEqual(execReplies(frames)[0], { t: "exec", id: "big", error: "TOO_LARGE" });
  ws.send(execFrame("a", "sleep"));
  await until(() => outText(frames).includes("▶"));
  ws.send(execFrame("b", "echo second"));
  await until(() => execReplies(frames).length === 2);
  assert.deepEqual(execReplies(frames)[1], { t: "exec", id: "b", error: "BUSY" });
  release();
  await until(() => execReplies(frames).length === 3);
  assert.equal(execReplies(frames)[2].id, "a");
  ws.send(execFrame("c", "echo third"));
  await until(() => execReplies(frames).length === 4);
  assert.equal(execReplies(frames)[3].id, "c", "free again once the first finished");
  ws.close();
});

test("a script that outlives the catalog's solve timeout is TIMEOUT, under timeout(1) with that many seconds", async () => {
  const r = rig({ solveTimeoutSec: 7 });
  servers.push(r.server);
  r.machine.handler = (req) => (scriptOf(req) === "sleep 99" ? { exitCode: 124, stdout: "partial" } : undefined);
  const { ws, frames } = await authorSocket(r);
  await until(() => frames.length >= 1);
  ws.send(execFrame("t1", "sleep 99"));
  await until(() => execReplies(frames).length === 1);
  assert.deepEqual(execReplies(frames)[0], { t: "exec", id: "t1", error: "TIMEOUT" });
  assert.equal(r.machine.execs.find((e) => scriptOf(e) === "sleep 99")!.cmd[3], "7");
  assert.ok(outText(frames).includes("timed out after 7s"));
  ws.close();
});

test("a socket holds up to the catalog's shells: each by its term, a fourth is LIMIT, a taken number is OPEN, and term.close ends one", async () => {
  const r = rig();
  servers.push(r.server);
  const { ws, frames } = await connect(r.server, `/lab-sessions/sess-1/socket?ticket=${ticket()}`);
  await until(() => r.machine.terminals.length === 1);

  ws.send(JSON.stringify({ t: "term.open", term: 2, cols: 90, rows: 20 }));
  await until(() => frames.some((f) => f.t === "term.open" && f.term === 2));
  assert.deepEqual(frames.find((f) => f.t === "term.open" && f.term === 2), { t: "term.open", term: 2, ok: true });
  const second = r.machine.terminals[1];
  ws.send(JSON.stringify({ t: "in", term: 2, d: "pwd\r" }));
  await until(() => second.written.length === 1);
  assert.deepEqual(r.machine.terminals[0].written, [], "keys for shell 2 never reach shell 1");
  second.emit("/home/learner/lab\r\n");
  await until(() => frames.some((f) => f.t === "out" && f.term === 2));

  ws.send(JSON.stringify({ t: "term.open", term: 2 }));
  ws.send(JSON.stringify({ t: "term.open", term: 3 }));
  await until(() => frames.filter((f) => f.t === "term.open").length === 3);
  ws.send(JSON.stringify({ t: "term.open", term: 4 }));
  await until(() => frames.filter((f) => f.t === "term.open").length === 4);
  const replies = frames.filter((f) => f.t === "term.open").map((f) => [f.term, f.ok, f.error]);
  assert.deepEqual(replies, [[2, true, undefined], [2, false, "OPEN"], [3, true, undefined], [4, false, "LIMIT"]]);

  ws.send(JSON.stringify({ t: "term.close", term: 2 }));
  await until(() => second.closed);
  second.exit();
  await until(() => frames.some((f) => f.t === "exit" && f.term === 2));
  ws.send(JSON.stringify({ t: "term.open", term: 2 }));
  await until(() => frames.filter((f) => f.t === "term.open").length === 5);
  assert.deepEqual(frames.filter((f) => f.t === "term.open").at(-1), { t: "term.open", term: 2, ok: true });
  ws.close();
});
