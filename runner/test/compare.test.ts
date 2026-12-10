import assert from "node:assert/strict";
import { test } from "node:test";
import { matches, valuesEqual } from "../src/compare.ts";

test("VALUE compares structurally and ignores formatting", () => {
  assert.ok(matches("VALUE", "[1, 2,3]\n", "[1,2,3]", 1e-6));
  assert.ok(matches("VALUE", '{"b":1,"a":[true,null]}', '{"a":[true,null],"b":1}', 1e-6));
  assert.ok(!matches("VALUE", "[1,2]", "[1,2,3]", 1e-6));
  assert.ok(!matches("VALUE", '"1"', "1", 1e-6));
  assert.ok(!matches("VALUE", "not json", "1", 1e-6));
});

test("VALUE compares doubles within the tolerance and integers exactly", () => {
  assert.ok(matches("VALUE", "0.30000000000000004", "0.3", 1e-9));
  assert.ok(matches("VALUE", "[1.0000004, 2]", "[1.0000005, 2]", 1e-6));
  assert.ok(!matches("VALUE", "0.31", "0.3", 1e-6));
  assert.ok(!matches("VALUE", "1000000001", "1000000000", 1e-6));
  assert.ok(matches("VALUE", "2.0", "2", 1e-6));
  assert.ok(valuesEqual(1e9 + 0.5, 1e9, 1e-6));
});

test("EXACT is byte equal after CRLF normalising", () => {
  assert.ok(matches("EXACT", "a\r\nb\r\n", "a\nb\n", 0));
  assert.ok(!matches("EXACT", "a\nb", "a\nb\n", 0));
  assert.ok(!matches("EXACT", "a b", "a  b", 0));
});

test("TOKENS compares whitespace-separated tokens", () => {
  assert.ok(matches("TOKENS", " 1  2\n3 ", "1 2 3", 0));
  assert.ok(!matches("TOKENS", "1 2", "1 2 3", 0));
  assert.ok(!matches("TOKENS", "1.0", "1", 0));
});

test("FLOAT compares numeric tokens within the tolerance and others exactly", () => {
  assert.ok(matches("FLOAT", "3.1415927 ok", "3.14159265 ok", 1e-6));
  assert.ok(!matches("FLOAT", "3.15 ok", "3.14 ok", 1e-6));
  assert.ok(!matches("FLOAT", "3.14 no", "3.14 ok", 1e-6));
  assert.ok(matches("FLOAT", "3", "3.0", 1e-6));
});
