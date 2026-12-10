import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";
import { loadStacks, parseStacks } from "../src/stacks.ts";
import { parentDirs, splitName, tarArchive } from "../src/tar.ts";
import { repoRoot } from "./fixtures.ts";
import { stacks, stacksText } from "./stack-fixtures.ts";

test("the catalog loads from the repository's contracts directory: eight stacks, each with an image, limits and its own files", () => {
  assert.equal(loadStacks().size, 8);
  assert.deepEqual([...stacks.keys()].sort(), ["java-maven", "java-spring-boot", "node-api", "python-fastapi", "python-pytest", "react-vite", "sql-postgres", "web-static"]);
  assert.equal(stacks.get("java-spring-boot")!.timeLimitSec, 180);
  assert.equal(stacks.get("java-maven")!.reportDir, true);
  assert.deepEqual(stacks.get("web-static")!.stackFiles.sort(), ["package.json", "vitest.config.js"]);
});

test("startup refuses a catalog the runner could not run", () => {
  assert.throws(() => parseStacks(stacksText.replace("--outputFile={report}", "--outputFile=r.xml")), /lacks \{report\}/);
  assert.throws(() => parseStacks(stacksText.replace("-DreportsDirectory={reportDir}", "-DreportsDirectory=r")), /lacks \{reportDir\}/);
  assert.throws(() => parseStacks(stacksText.replace("language: sql", "language: cobol")), /language cobol/);
  assert.throws(() => parseStacks(stacksText.replace("stackFiles: [pytest.ini, conftest.py]", "stackFiles: [pytest.ini]")), /stackFiles differ/);
  assert.throws(() => parseStacks("stacks: []"), /lists no stack/);
});

test("images/build.sh tags every image the stack catalog names, from a directory that exists", () => {
  const script = readFileSync(resolve(repoRoot, "runner/images/build.sh"), "utf8");
  for (const stack of stacks.values()) {
    assert.ok(script.includes(stack.image), `build.sh does not tag ${stack.image}`);
    const dir = new RegExp(`(\\S+) ${stack.image.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`).exec(script)![1];
    assert.ok(statSync(resolve(repoRoot, "runner/images", dir, "Dockerfile")).isFile(), `${dir}/Dockerfile`);
  }
});

test("a tar archive extracts with the real tar, long paths and non-ASCII names included", () => {
  const dir = mkdtempSync(join(tmpdir(), "cinx-tar-"));
  const archive = join(dir, "a.tar");
  const long = `${"d".repeat(60)}/${"e".repeat(60)}/${"f".repeat(60)}/tệp.txt`;
  const entries = [
    ...parentDirs(["src/a.txt", long]).map((path) => ({ path, mode: 0o755, uid: 1, gid: 1 })),
    { path: "src/a.txt", content: "xin chào\n", mode: 0o644, uid: 1, gid: 1 },
    { path: long, content: "x".repeat(700), mode: 0o644, uid: 1, gid: 1 },
    { path: "empty.txt", content: "", mode: 0o644, uid: 1, gid: 1 },
  ];
  writeFileSync(archive, tarArchive(entries, 1_700_000_000));
  const out = join(dir, "out");
  mkdirSync(out);
  execFileSync("tar", ["-x", "-f", archive, "-C", out]);
  assert.equal(readFileSync(join(out, "src/a.txt"), "utf8"), "xin chào\n");
  assert.equal(readFileSync(join(out, long), "utf8").length, 700);
  assert.equal(readFileSync(join(out, "empty.txt"), "utf8"), "");
  assert.deepEqual(readdirSync(out).sort(), ["d".repeat(60), "empty.txt", "src"]);
});

test("a path longer than ustar can split is refused by the writer", () => {
  assert.equal(splitName("a".repeat(101)), null);
  assert.throws(() => tarArchive([{ path: "a".repeat(101), content: "", mode: 0o644, uid: 0, gid: 0 }]), /too long/);
  assert.deepEqual(parentDirs(["a/b/c.txt", "a/d.txt", "e.txt"]), ["a", "a/b"]);
});
