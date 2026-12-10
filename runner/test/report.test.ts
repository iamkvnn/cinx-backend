import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { locate, parseReports, parseXml } from "../src/report.ts";

const here = dirname(fileURLToPath(import.meta.url));
const fixture = (name: string) => readFileSync(resolve(here, "reports", name), "utf8");
const known = new Set([
  "tests/test_mix.py",
  "tests/test_broken_import.py",
  "tests/mix.test.js",
  "tests/broken.test.js",
  "src/test/java/lab/CalcTest.java",
]);
const rows = (docs: string[]) => parseReports(docs, known).tests.map((t) => [t.testId, t.status]);

test("pytest: the dotted module becomes the file, a class joins the name path, parametrized ids stay as pytest wrote them", () => {
  assert.deepEqual(rows([fixture("pytest.xml")]), [
    ["tests/test_mix.py::test_ok", "PASSED"],
    ["tests/test_mix.py::test_bad", "FAILED"],
    ["tests/test_mix.py::test_later", "SKIPPED"],
    ["tests/test_mix.py::test_error", "ERROR"],
    ["tests/test_mix.py::test_param[1]", "PASSED"],
    ["tests/test_mix.py::test_param[2]", "FAILED"],
    ["tests/test_mix.py::TestGroup > test_inner", "PASSED"],
  ]);
});

test("pytest: a failure keeps its message and traceback, an error its message, a skip its reason; the time is in milliseconds", () => {
  const tests = parseReports([fixture("pytest.xml")], known).tests;
  const bad = tests.find((t) => t.name === "test_bad")!;
  assert.match(bad.message!, /AssertionError: assert 'Số đỏ' == 'Lão Hạc'/);
  assert.match(bad.message!, /tests\/test_mix\.py:7/);
  assert.match(tests.find((t) => t.name === "test_error")!.message!, /fixture exploded/);
  assert.match(tests.find((t) => t.name === "test_later")!.message!, /not yet/);
  assert.equal(tests.find((t) => t.name === "test_ok")!.message, null);
  assert.ok(tests.every((t) => Number.isInteger(t.timeMs) && t.timeMs >= 0));
});

test("pytest: a collection failure is reported as such, with its message", () => {
  const parsed = parseReports([fixture("pytest-collect.xml")], known);
  assert.match(parsed.collectionError!, /ModuleNotFoundError: No module named 'nothing_here'/);
});

test("Vitest: the classname is the file, a describe chain is joined with ' > ', entities are decoded", () => {
  assert.deepEqual(rows([fixture("vitest.xml")]), [
    ["tests/broken.test.js::tests/broken.test.js", "FAILED"],
    ["tests/mix.test.js::passes", "PASSED"],
    ["tests/mix.test.js::fails", "FAILED"],
    ["tests/mix.test.js::skipped", "SKIPPED"],
    ["tests/mix.test.js::group > inner > deep test", "PASSED"],
    ["tests/mix.test.js::group > throws", "FAILED"],
  ]);
  const fails = parseReports([fixture("vitest.xml")], known).tests.find((t) => t.name === "fails")!;
  assert.match(fails.message!, /expected 'a & b <c>' to be 'x'/);
});

test("Vitest: one file that cannot load is an ordinary failure while other tests ran, and a build error when nothing else did", () => {
  assert.equal(parseReports([fixture("vitest.xml")], known).collectionError, null);
  const only = fixture("vitest.xml").replace(/<testsuite name="tests\/mix\.test\.js"[\s\S]*<\/testsuite>\s*<\/testsuites>/, "</testsuites>");
  const parsed = parseReports([only], known);
  assert.equal(parsed.tests.length, 1);
  assert.ok(parsed.collectionError);
});

test("Surefire: the class file maps to its source path, a nested class joins the name path, CDATA and entities decode, frames are trimmed", () => {
  const parsed = parseReports([fixture("surefire-CalcTest.xml")], known);
  assert.deepEqual(parsed.tests.map((t) => [t.testId, t.status]), [
    ["src/test/java/lab/CalcTest.java::errors", "ERROR"],
    ["src/test/java/lab/CalcTest.java::adds", "PASSED"],
    ["src/test/java/lab/CalcTest.java::fails", "FAILED"],
    ["src/test/java/lab/CalcTest.java::later", "SKIPPED"],
    ["src/test/java/lab/CalcTest.java::param(int)[1]", "PASSED"],
    ["src/test/java/lab/CalcTest.java::param(int)[2]", "PASSED"],
    ["src/test/java/lab/CalcTest.java::Inner > nested", "PASSED"],
  ]);
  assert.match(parsed.tests[2].message!, /sum <wrong> & off ==> expected: <6> but was: <5>/);
  assert.ok(parsed.tests[2].message!.split("\n").filter((l) => /^\s+at /.test(l)).length <= 5);
});

test("Surefire: several files are read together, in the order given", () => {
  const one = fixture("surefire-CalcTest.xml");
  const two = one.replaceAll("lab.CalcTest", "lab.OtherTest");
  const files = new Set([...known, "src/test/java/lab/OtherTest.java"]);
  const tests = parseReports([one, two], files).tests;
  assert.equal(tests.length, 14);
  assert.equal(tests[7].file, "src/test/java/lab/OtherTest.java");
});

test("test ids are the same on every run of the same report, and a repeated name gets a numbered id", () => {
  const first = rows([fixture("pytest.xml")]);
  assert.deepEqual(rows([fixture("pytest.xml")]), first);
  const twice = `<testsuite><testcase classname="tests.test_mix" name="same" time="0"/><testcase classname="tests.test_mix" name="same" time="0"/></testsuite>`;
  assert.deepEqual(rows([twice]).map((r) => r[0]), ["tests/test_mix.py::same", "tests/test_mix.py::same #2"]);
});

test("a classname that matches no known file stays as the file name", () => {
  assert.deepEqual(locate("pkg.Unknown", "t", known), { file: "pkg.Unknown", namePath: "t" });
  assert.deepEqual(locate("", "t", known), { file: "unknown", namePath: "t" });
});

test("a message is cut to 4 KB", () => {
  const long = "x".repeat(10_000);
  const doc = `<testsuite><testcase classname="a" name="n" time="0.5"><failure message="m">${long}</failure></testcase></testsuite>`;
  const [t] = parseReports([doc], known).tests;
  assert.ok(Buffer.byteLength(t.message!) <= 4096);
  assert.equal(t.timeMs, 500);
});

test("a malformed document reports nothing and does not hide the documents beside it", () => {
  const tests = parseReports(["<testsuite><testcase", fixture("pytest-collect.xml").slice(0, 40), fixture("pytest.xml")], known).tests;
  assert.equal(tests.length, 7);
  assert.throws(() => parseXml("<a><b></a>"), /does not match/);
  assert.throws(() => parseXml(""), /no element/);
});

test("the reader survives entities, CDATA, comments, a '>' inside an attribute and hostile nesting", () => {
  const node = parseXml(`<?xml version="1.0"?><!-- c --><r a="x &gt; y &#233; &#x41;" b='1>2'><![CDATA[<raw>]]>t&amp;u<e/></r>`).children[0];
  assert.equal(node.attrs.a, "x > y é A");
  assert.equal(node.attrs.b, "1>2");
  assert.equal(node.text, "<raw>t&u");
  assert.throws(() => parseXml("<a>".repeat(200)), /nested too deep/);
});

test("a file named from the work dir or with a leading ./ is made project-relative, and a test source beats a main file of the same name", () => {
  assert.deepEqual(locate("/work/tests/mix.test.js", "t", known), { file: "tests/mix.test.js", namePath: "t" });
  assert.deepEqual(locate("./tests/mix.test.js", "t", known), { file: "tests/mix.test.js", namePath: "t" });
  const both = new Set(["src/main/java/lab/CalcTest.java", "src/test/java/lab/CalcTest.java"]);
  assert.equal(locate("lab.CalcTest", "t", both).file, "src/test/java/lab/CalcTest.java");
  assert.equal(locate("lab.CalcTest$Inner", "t", both).file, "src/test/java/lab/CalcTest.java");
});
