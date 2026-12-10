import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import { parse } from "yaml";
import { PRIVATE_RANGES, squidConf } from "../images/squid-conf.mjs";
import { envCatalog } from "./lab-fixtures.ts";
import { repoRoot } from "./fixtures.ts";

const conf = squidConf(envCatalog.egress);

test("the proxy config allows exactly the catalog's hosts", () => {
  const line = conf.split("\n").find((l) => l.startsWith("acl allowed_domains dstdomain "))!;
  assert.deepEqual(line.split(" ").slice(3), envCatalog.egress);
  assert.ok(conf.includes("http_access allow allowed_domains\nhttp_access deny all"));
  assert.ok(!conf.includes("example.com"));
});

test("private, loopback, link-local and metadata ranges are denied before the allow rule", () => {
  for (const range of ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "127.0.0.0/8", "fc00::/7", "fe80::/10", "::1"]) assert.ok(PRIVATE_RANGES.includes(range), range);
  assert.ok(conf.indexOf("http_access deny to_private") < conf.indexOf("http_access allow allowed_domains"));
  assert.ok(conf.indexOf("http_access deny lab_dst") < conf.indexOf("http_access allow allowed_domains"));
});

test("CONNECT only to 443, plain HTTP only to 80 and 443", () => {
  assert.ok(conf.includes("acl SSL_ports port 443"));
  assert.ok(conf.includes("http_access deny CONNECT !SSL_ports"));
  assert.ok(conf.includes("acl Safe_ports port 80 443"));
  assert.ok(conf.includes("http_access deny !Safe_ports"));
});

test("port 3129 is the runner's: destinations in the machine pool only, never usable from a machine", () => {
  assert.ok(conf.includes("http_port 3129"));
  const lines = conf.split("\n");
  const order = ["http_access deny runner_port lab_net", "http_access allow runner_port lab_dst", "http_access deny runner_port", "http_access deny !Safe_ports"].map((l) => lines.indexOf(l));
  assert.ok(order.every((i) => i >= 0) && [...order].sort((a, b) => a - b).join() === order.join(), "the runner_port rules come first, in order");
  assert.ok(conf.includes("acl lab_net src __LAB_POOL__") && conf.includes("acl lab_dst dst __LAB_POOL__"), "the whole machine pool is filled in at run time");
  assert.ok(!conf.includes("__LAB_SUBNET__"));
});

test("one machine cannot reach another through 3128: the pool is denied there before anything is allowed, and it is inside the private ranges", () => {
  const sh = (pool: string) => squidConf(envCatalog.egress).replaceAll("__LAB_POOL__", pool);
  const filled = sh("10.213.0.0/16");
  assert.ok(filled.includes("acl lab_dst dst 10.213.0.0/16"));
  assert.ok(filled.indexOf("http_access deny lab_dst") < filled.indexOf("http_access allow allowed_domains"));
  assert.ok(PRIVATE_RANGES.includes("10.0.0.0/8"), "the default pool is a private range, so to_private denies it too");
});

test("the catalog is read the way build.sh reads it; a bad entry or an empty list is refused", () => {
  const doc = parse(readFileSync(resolve(repoRoot, "contracts/labs/cinx-lab-environments.yaml"), "utf8")) as { egress: string[] };
  assert.equal(squidConf(doc.egress), conf);
  assert.throws(() => squidConf([]), /empty/);
  assert.throws(() => squidConf(["bad host"]), /dstdomain/);
  assert.throws(() => squidConf(["x.com\nhttp_access allow all"]), /dstdomain/);
});
