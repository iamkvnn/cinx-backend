import assert from "node:assert/strict";
import { test } from "node:test";
import { errorOf, FS_ROOT, FsFailure, normalisePath, parseEntries, runFsOperation } from "../src/files.ts";
import { FakeMachine } from "./lab-fixtures.ts";

const outside = (p: unknown) => assert.throws(() => normalisePath(p), (e: unknown) => e instanceof FsFailure && e.code === "OUTSIDE", String(p));

test("paths under /home/learner are accepted and normalised", () => {
  assert.equal(normalisePath("/home/learner"), "/home/learner");
  assert.equal(normalisePath("/home/learner/"), "/home/learner");
  assert.equal(normalisePath("/home/learner/lab/server.js"), "/home/learner/lab/server.js");
  assert.equal(normalisePath("/home/learner//lab/./a/../b.txt"), "/home/learner/lab/b.txt");
  assert.equal(normalisePath("/home/learner/lab/"), "/home/learner/lab");
});

test("a path outside the tree, relative, or climbing out of it is OUTSIDE", () => {
  for (const p of ["/etc/passwd", "/", "/home", "/home/learnerx", "/home/learner/../..", "/home/learner/../../etc/passwd", "lab/a.txt", "", "~/a", "/home/learner/a\0b", 5, null, undefined, "/home/learner/" + "a/".repeat(3000)]) outside(p);
});

test("errors map by the script's exit code first, then by what the tool said", () => {
  assert.equal(errorOf(10, "", false), "NOT_FOUND");
  assert.equal(errorOf(11, "", false), "DENIED");
  assert.equal(errorOf(12, "", false), "TOO_LARGE");
  assert.equal(errorOf(13, "", false), "BINARY");
  assert.equal(errorOf(1, "mkdir: cannot create directory: Permission denied", false), "DENIED");
  assert.equal(errorOf(1, "mv: cannot stat 'x': No such file or directory", false), "NOT_FOUND");
  assert.equal(errorOf(1, "weird", false), "FAILED");
  assert.equal(errorOf(null, "", true), "FAILED");
});

test("find's records parse: writable flag, directory flag, size, a name with a tab, directories first", () => {
  const out = ["w\tf\t812\tserver.js", "r\td\t4096\tnode_modules", "w\tf\t0\ta\tb.txt", "w\td\t4096\tsrc"].join("\0") + "\0";
  assert.deepEqual(parseEntries(out), [
    { name: "node_modules", dir: true, size: 4096, writable: false },
    { name: "src", dir: true, size: 4096, writable: true },
    { name: "a\tb.txt", dir: false, size: 0, writable: true },
    { name: "server.js", dir: false, size: 812, writable: true },
  ]);
  assert.deepEqual(parseEntries(""), []);
});

test("an operation runs as learner with the path as an argument, never inside the script", async () => {
  const m = new FakeMachine("m", () => ({ stdout: "w\nhello" }));
  const evil = "/home/learner/lab/$(touch pwned); `id`.txt";
  const res = await runFsOperation(m, { op: "read", path: evil });
  assert.deepEqual(res, { ok: true, content: "hello", writable: true });
  const exec = m.execs[0];
  assert.equal(exec.user, "learner");
  assert.equal(exec.cmd.at(-1), evil);
  assert.ok(!exec.cmd[5].includes("pwned"), "the script text does not carry the path");
});

test("read marks a file the learner cannot write as read-only", async () => {
  const m = new FakeMachine("m", () => ({ stdout: "r\nroot's file\n" }));
  assert.deepEqual(await runFsOperation(m, { op: "read", path: "/home/learner/x" }), { ok: true, content: "root's file\n", writable: false });
});

test("write sends the content on stdin, refuses over 1 MB without a round trip, and OUTSIDE paths never reach the machine", async () => {
  const m = new FakeMachine("m");
  assert.deepEqual(await runFsOperation(m, { op: "write", path: "/home/learner/lab/a.txt", content: "héllo" }), { ok: true });
  assert.equal(m.execs[0].stdin, "héllo");
  assert.deepEqual(await runFsOperation(m, { op: "write", path: "/home/learner/lab/big", content: "x".repeat(1024 * 1024 + 1) }), { ok: false, error: "TOO_LARGE" });
  assert.deepEqual(await runFsOperation(m, { op: "read", path: "/etc/shadow" }), { ok: false, error: "OUTSIDE" });
  assert.deepEqual(await runFsOperation(m, { op: "rename", path: "/home/learner/a", to: "/tmp/a" }), { ok: false, error: "OUTSIDE" });
  assert.equal(m.execs.length, 1);
});

test("the home directory itself cannot be deleted or renamed", async () => {
  const m = new FakeMachine("m");
  assert.deepEqual(await runFsOperation(m, { op: "delete", path: FS_ROOT }), { ok: false, error: "OUTSIDE" });
  assert.deepEqual(await runFsOperation(m, { op: "rename", path: `${FS_ROOT}/`, to: `${FS_ROOT}/x` }), { ok: false, error: "OUTSIDE" });
  assert.equal(m.execs.length, 0);
});

test("a failing script becomes its error code, an exec that throws becomes FAILED", async () => {
  assert.deepEqual(await runFsOperation(new FakeMachine("m", () => ({ exitCode: 11 })), { op: "write", path: "/home/learner/x", content: "" }), { ok: false, error: "DENIED" });
  assert.deepEqual(await runFsOperation(new FakeMachine("m", () => ({ exitCode: 13 })), { op: "read", path: "/home/learner/x" }), { ok: false, error: "BINARY" });
  const broken = new FakeMachine("m", () => {
    throw new Error("docker is gone");
  });
  assert.deepEqual(await runFsOperation(broken, { op: "list", path: FS_ROOT }), { ok: false, error: "FAILED" });
});
