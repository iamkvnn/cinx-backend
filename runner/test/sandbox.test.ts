import assert from "node:assert/strict";
import { test } from "node:test";
import { buildCreateOptions } from "../src/docker.ts";
import { containerSpec, RUNNER_LABEL } from "../src/sandbox.ts";
import { catalog, testConfig } from "./fixtures.ts";

test("a sandbox container has no network, a read-only root, a tmpfs work dir, no capabilities and hard limits", () => {
  const spec = containerSpec(catalog.runtimes.get("python-3.12")!, 256, "att-1", testConfig);
  const o = buildCreateOptions(spec);
  const h = o.HostConfig!;
  assert.equal(o.Image, "cinx-runner/python:3.12");
  assert.equal(h.NetworkMode, "none");
  assert.equal(o.NetworkDisabled, undefined, "mode none carries the network off and keeps /etc/hosts");
  assert.equal(h.ReadonlyRootfs, true);
  assert.deepEqual(h.CapDrop, ["ALL"]);
  assert.deepEqual(h.SecurityOpt, ["no-new-privileges"]);
  assert.equal(h.Privileged, false);
  assert.equal(h.Memory, 256 * 1024 * 1024);
  assert.equal(h.MemorySwap, h.Memory);
  assert.equal(h.PidsLimit, 256);
  assert.equal(h.NanoCpus, 1e9);
  assert.equal(h.Runtime, "runc");
  assert.equal(h.Init, false, "pid 1 must be the keeper process, which a kill from inside cannot stop");
  assert.equal(o.User, "10001:10001");
  assert.equal(o.WorkingDir, "/work");
  assert.equal(o.Labels![RUNNER_LABEL], "1");
  assert.equal(o.Labels!["cinx.runner.attempt"], "att-1");
  assert.match(h.Tmpfs!["/work"], /exec/);
  assert.match(h.Tmpfs!["/work"], /uid=10001/);
  assert.equal(h.Binds, undefined, "no host filesystem is mounted");
  assert.equal(h.Mounts, undefined);
});

test("RUNNER_CONTAINER_RUNTIME decides the OCI runtime", () => {
  const spec = containerSpec(catalog.runtimes.get("java-21")!, 256, "a", { ...testConfig, docker: { ...testConfig.docker, containerRuntime: "runsc" } });
  assert.equal(buildCreateOptions(spec).HostConfig!.Runtime, "runsc");
});

test("a lab's small memory limit is raised to what the runtime's compiler needs", () => {
  assert.equal(containerSpec(catalog.runtimes.get("node-22-ts")!, 64, "a", testConfig).memoryMb, 384);
  assert.equal(containerSpec(catalog.runtimes.get("python-3.12")!, 512, "a", testConfig).memoryMb, 512);
});
