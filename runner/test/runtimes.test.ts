import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import { DRIVER_RUNTIME_IDS, loadCatalog, parseCatalog } from "../src/runtimes.ts";
import { catalog, catalogText, repoRoot } from "./fixtures.ts";

test("the contract's runtimes match the runner's driver table", () => {
  assert.deepEqual([...catalog.runtimes.keys()].sort(), [...DRIVER_RUNTIME_IDS].sort());
  assert.equal(catalog.runtimes.get("java-21")!.programFileName, "Main.java");
  assert.equal(catalog.runtimes.get("python-3.12")!.programFileName, "solution.py");
});

test("startup refuses a catalog with an unknown or a missing runtime", () => {
  assert.throws(() => parseCatalog(catalogText.replace("id: cpp-gcc14", "id: cpp-gcc15")), /catalog runtimes are/);
  assert.throws(() => parseCatalog(catalogText.replace("id: postgres-16", "id: postgres-17")), /postgres-17/);
});

test("startup refuses a catalog whose value types differ from the drivers'", () => {
  assert.throws(() => parseCatalog(catalogText.replace("structures: [ListNode, TreeNode]", "structures: [ListNode, TreeNode, Graph]")), /valueTypes\.structures/);
});

test("the catalog loads from the repository's contracts directory", () => {
  assert.equal(loadCatalog().runtimes.size, 6);
});

test("images/build.sh tags every image the catalog names", () => {
  const script = readFileSync(resolve(repoRoot, "runner/images/build.sh"), "utf8");
  for (const image of new Set([...catalog.runtimes.values()].map((r) => r.image))) {
    assert.ok(script.includes(image), `build.sh does not tag ${image}`);
  }
});
