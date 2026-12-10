import assert from "node:assert/strict";
import { test } from "node:test";
import { checkPool, parseCidr, pickSubnet } from "../src/labnet.ts";

test("a pool is an IPv4 CIDR from /8 to /28; anything else is refused", () => {
  assert.equal(checkPool(" 10.213.0.0/16 "), "10.213.0.0/16");
  for (const bad of ["", "10.213.0.0", "10.213.0.0/29", "10.213.0.0/7", "300.1.1.1/16", "fd00::/8", "10.0.0.0/16/1"]) assert.throws(() => checkPool(bad), /RUNNER_LAB_POOL/, bad);
});

test("parseCidr aligns the base and gives the range", () => {
  assert.deepEqual(parseCidr("10.0.0.5/24"), { start: 167772160, end: 167772160 + 256, len: 24 });
  assert.equal(parseCidr("nope"), null);
});

test("pickSubnet gives a /28 inside the pool that overlaps nothing in use, wrapping round, and null when the pool is full", () => {
  assert.equal(pickSubnet("10.213.0.0/16", [], 0), "10.213.0.0/28");
  assert.equal(pickSubnet("10.213.0.0/16", [], 3), "10.213.0.48/28");
  assert.equal(pickSubnet("10.213.0.0/16", ["10.213.0.0/28", "10.213.0.16/28"], 0), "10.213.0.32/28");
  assert.equal(pickSubnet("10.213.0.0/16", ["10.213.0.0/24"], 0), "10.213.1.0/28", "a bigger network in use covers many candidates");
  assert.equal(pickSubnet("10.213.0.0/16", ["10.213.0.0/16"], 5), null);
  assert.equal(pickSubnet("10.213.0.0/28", [], 7), "10.213.0.0/28", "the index wraps");
  assert.equal(pickSubnet("10.213.0.0/28", ["10.213.0.8/29"], 0), null, "a smaller network inside the candidate blocks it");
  assert.equal(pickSubnet("10.213.0.0/16", ["172.17.0.0/16", "garbage", ""], 0), "10.213.0.0/28", "unrelated and unparsable entries are ignored");
  for (const from of [0, 1234, 2 ** 31 - 1]) assert.match(pickSubnet("10.213.0.0/16", [], from)!, /^10\.213\.\d+\.\d+\/28$/);
});
