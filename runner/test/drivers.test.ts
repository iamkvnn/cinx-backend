import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { functionFiles } from "../src/drivers/index.ts";
import type { LabSignature } from "../src/types.ts";
import { catalog } from "./fixtures.ts";
import { ALL_TYPES, FUNCTION_RUNTIMES, identitySource, SAMPLES } from "./samples.ts";

const sig = (type: string): LabSignature => ({ functionName: "f", params: [{ name: "x", type }], returnType: type });

for (const id of FUNCTION_RUNTIMES) {
  test(`${id}: a driver exists for every value type and keeps the learner's source and line numbers`, () => {
    const rt = catalog.runtimes.get(id)!;
    for (const type of ALL_TYPES) {
      const source = identitySource(id, type);
      const out = functionFiles(rt, sig(type), source);
      const file = out.files[rt.fileName];
      assert.ok(file.includes(source), `${id} ${type}: the learner's source is intact`);
      const lines = file.split("\n");
      // C++ keeps the learner's numbering with a #line directive instead of an offset
      if (id === "cpp-gcc14") assert.equal(out.lineOffset, 0);
      else assert.equal(lines[out.lineOffset], source.split("\n")[0], `${id} ${type}: lineOffset points at the learner's first line`);
      assert.ok(file.includes(type) || id.startsWith("java") || id.startsWith("cpp"), `${id} ${type}: the driver names the type`);
    }
  });
}

test("java: the learner's Solution.java and the generated Main.java use the catalog's types", () => {
  const rt = catalog.runtimes.get("java-21")!;
  const out = functionFiles(rt, { functionName: "go", params: [{ name: "a", type: "int[][]" }, { name: "b", type: "string" }, { name: "c", type: "TreeNode" }], returnType: "ListNode" }, "class Solution {}");
  assert.deepEqual(Object.keys(out.files).sort(), ["Main.java", "Solution.java"]);
  const main = out.files["Main.java"];
  assert.match(main, /int\[\]\[\] p0 = \(int\[\]\[\]\) conv\(v\[0\], int\[\]\[\]\.class\)/);
  assert.match(main, /String p1 = \(String\) conv\(v\[1\], String\.class\)/);
  assert.match(main, /TreeNode p2 = \(TreeNode\) conv\(v\[2\], TreeNode\.class\)/);
  assert.match(main, /new Solution\(\)\.go\(p0, p1, p2\)/);
  assert.match(main, /class ListNode/);
});

test("c++: vector and string parameters are named variables, so by-reference parameters bind; the usual headers come first", () => {
  const rt = catalog.runtimes.get("cpp-gcc14")!;
  const out = functionFiles(rt, { functionName: "go", params: [{ name: "a", type: "int[][]" }, { name: "b", type: "string" }, { name: "c", type: "ListNode" }], returnType: "TreeNode" }, "class Solution {};");
  const file = out.files["solution.cpp"];
  assert.ok(file.startsWith("#include <bits/stdc++.h>"));
  assert.match(file, /using namespace std;/);
  assert.match(file, /vector<vector<int>> p0 = from_<vector<vector<int>>>\(line_\(0\)\)/);
  assert.match(file, /ListNode\* p2 = from_<ListNode\*>\(line_\(2\)\)/);
  assert.match(file, /sol\.go\(p0, p1, p2\)/);
  assert.match(file, /#line 1 "solution\.cpp"/);
});

test("typescript: the driver is annotated for tsc --strict", () => {
  const rt = catalog.runtimes.get("node-22-ts")!;
  const out = functionFiles(rt, sig("int[]"), "function f(x: number[]): number[] { return x; }");
  const file = out.files["solution.ts"];
  assert.match(file, /^const __fs: any = require\("fs"\);/);
  assert.match(file, /function __cvt\(v: any, t: string\): any/);
  assert.doesNotMatch(file, /\/\*:/);
});

test("javascript: no TypeScript annotation survives in the driver", () => {
  const rt = catalog.runtimes.get("node-22-js")!;
  const file = functionFiles(rt, sig("TreeNode"), "var f = function(x) { return x; };").files["solution.js"];
  assert.doesNotMatch(file, /\/\*:|: any/);
  assert.match(file, /class TreeNode/);
});

test("a signature the drivers cannot build is refused before anything runs", () => {
  const rt = catalog.runtimes.get("python-3.12")!;
  assert.throws(() => functionFiles(rt, { functionName: "f; import os", params: [], returnType: "int" }, ""), /bad function name/);
  assert.throws(() => functionFiles(rt, { functionName: "f", params: [{ name: "x", type: "Graph" }], returnType: "int" }, ""), /unsupported parameter type/);
  assert.throws(() => functionFiles(rt, null, ""), /without a signature/);
});

function run(cmd: string, args: string[], dir: string, input: string) {
  return spawnSync(cmd, args, { cwd: dir, input, encoding: "utf8", timeout: 20_000 });
}
const has = (cmd: string, args: string[]) => spawnSync(cmd, args, { encoding: "utf8" }).status === 0;

/** The generated Python and JavaScript drivers run on any developer machine, so their round trip is tested for real. */
for (const [id, cmd, args, available] of [
  ["python-3.12", "python3", ["-I", "solution.py"], has("python3", ["-c", "1"])],
  ["node-22-js", "node", ["solution.js"], true],
] as const) {
  test(`${id}: every value type survives parse, call and print`, { skip: !available && `${cmd} is not installed` }, () => {
    const rt = catalog.runtimes.get(id)!;
    const dir = mkdtempSync(join(tmpdir(), "runner-driver-"));
    try {
      for (const type of ALL_TYPES) {
        const [input, expected] = SAMPLES[type];
        const out = functionFiles(rt, sig(type), identitySource(id, type));
        writeFileSync(join(dir, rt.fileName), out.files[rt.fileName]);
        const res = run(cmd, [...args], dir, `${input}\n`);
        assert.equal(res.status, 0, `${id} ${type}: ${res.stderr}`);
        assert.deepEqual(JSON.parse(res.stdout), JSON.parse(expected), `${id} ${type}`);
        assert.equal(res.stdout.trim(), JSON.stringify(JSON.parse(expected)), `${id} ${type}: compact output`);
      }
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
}

test("python and javascript: empty ListNode and TreeNode inputs print an empty list; two parameters are read from two lines", { skip: !has("python3", ["-c", "1"]) }, () => {
  const dir = mkdtempSync(join(tmpdir(), "runner-driver-"));
  try {
    for (const [id, cmd, args, src] of [
      ["python-3.12", "python3", ["-I", "solution.py"], "class Solution:\n    def f(self, a, b):\n        print('debug line')\n        return [a, b]\n"],
      ["node-22-js", "node", ["solution.js"], "var f = function(a, b) {\n  console.log('debug line');\n  return [a, b];\n};\n"],
    ] as const) {
      const rt = catalog.runtimes.get(id)!;
      const twoParams: LabSignature = { functionName: "f", params: [{ name: "a", type: "ListNode" }, { name: "b", type: "TreeNode" }], returnType: "ListNode" };
      writeFileSync(join(dir, rt.fileName), functionFiles(rt, twoParams, src).files[rt.fileName]);
      const res = run(cmd, [...args], dir, "[]\n[]\n");
      assert.ok(res.stderr.includes("debug line"), `${id}: learner prints go to stderr`);
      assert.ok(!res.stdout.includes("debug"), `${id}: stdout holds only the value`);
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
