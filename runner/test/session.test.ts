import assert from "node:assert/strict";
import { afterEach, mock, test } from "node:test";
import { machineCreateOptions, MACHINE_CAPS } from "../src/labdocker.ts";
import { LABELS } from "../src/labmachine.ts";
import { MalformedMessage } from "../src/job.ts";
import { parseSessionRequest, processSessionDelivery, SessionService, type SessionRequest } from "../src/session.ts";
import { envBundle, envCatalog, FakeLab, FakeMachine, flush, labConfig, recorder } from "./lab-fixtures.ts";

afterEach(() => mock.timers.reset());

const START: SessionRequest = { sessionId: "sess-1", action: "START", lessonId: "les-1", releaseId: "rel-1", contentHash: "hash-1", purpose: "LEARN", minutes: 60, requestedAt: "2026-11-15T10:00:00Z" };
const T0 = Date.parse("2026-11-15T10:00:00Z");

function make(opts: { lab?: FakeLab; maxSessions?: number; bundle?: typeof envBundle } = {}) {
  const lab = opts.lab ?? new FakeLab();
  const rec = recorder();
  const logs: string[] = [];
  const config = { ...labConfig, lab: { ...labConfig.lab, maxSessions: opts.maxSessions ?? 6 } };
  const service = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => opts.bundle ?? envBundle, publish: rec.publish, log: (m) => logs.push(m) });
  return { lab, rec, service, logs };
}

test("a START builds the machine, runs setup as root and reports STARTING, STARTING, READY with expiresAt = now + minutes", async () => {
  mock.timers.enable({ apis: ["setTimeout", "Date"], now: T0 });
  const { lab, rec, service } = make();
  await service.handle(START);
  assert.deepEqual(rec.statuses(), ["STARTING:BOOTING", "STARTING:SETUP", "READY"]);
  const ready = rec.updates.at(-1)!;
  assert.equal(ready.expiresAt, new Date(T0 + 60 * 60_000).toISOString());
  assert.equal(ready.startedAt, new Date(T0).toISOString());
  assert.equal(lab.machines.length, 1);
  const setup = lab.machines[0].execs.find((e) => e.cmd[0] === "bash" && e.cmd[2].startsWith("set -o pipefail"))!;
  assert.equal(setup.user, "root");
  assert.equal(setup.cmd[5], "echo setting-up");
  assert.equal(setup.cmd[3], "bash");
  assert.equal(setup.cmd[4], "300", "the catalog's setup timeout");
  assert.ok(service.view("sess-1"));
  assert.deepEqual(service.view("sess-1")!.previewPorts, [8080], "a bundle with one previewPort still previews it");
});

test("the machine is created from the catalog's image and size with the labels a restart needs", async () => {
  const { lab, service } = make();
  await service.handle({ ...START, idleMinutes: 20 });
  const spec = lab.specs[0];
  assert.equal(spec.image, "cinx-lab-env-ubuntu-base:1");
  assert.equal(spec.name, "cinx-lab-sess-1");
  assert.match(spec.hostname, /^lab-[a-z0-9]{1,8}$/);
  assert.equal(spec.cpus, 1);
  assert.equal(spec.memoryMb, 1024);
  assert.equal(spec.pidsLimit, 512);
  assert.equal(spec.diskMb, 2048);
  assert.equal(spec.containerRuntime, "runc");
  assert.equal(spec.workDir, "/home/learner/lab");
  assert.equal(spec.labels["cinx.runner"], "1");
  assert.equal(spec.labels[LABELS.session], "sess-1");
  assert.equal(spec.labels[LABELS.idle], "20");
  assert.equal(spec.labels[LABELS.preview], "8080");
  assert.equal(spec.labels[LABELS.purpose], "LEARN");
  assert.equal(service.view("sess-1")!.purpose, "LEARN");
  assert.ok(Date.parse(spec.labels[LABELS.expires]) > Date.now() + 60 * 60_000, "the label is an upper bound that covers setup");
  assert.ok(spec.env.includes("http_proxy=http://lab-proxy:3128") && spec.env.includes("NO_PROXY=localhost,127.0.0.1"));
});

test("the Docker options: limits, init, the minimal capabilities, no no-new-privileges, the lab network only; the disk limit only when asked", () => {
  const { lab, service } = make();
  void service;
  void lab;
  const spec = { image: "i", name: "n", hostname: "lab-x", workDir: "/home/learner/lab", containerRuntime: "runc", cpus: 1, memoryMb: 1024, diskMb: 2048, pidsLimit: 512, labels: { a: "b" }, env: ["x=y"] };
  const o = machineCreateOptions(spec, "cinx-lab-net", true);
  const h = o.HostConfig!;
  assert.equal(h.NetworkMode, "cinx-lab-net");
  assert.deepEqual(Object.keys(o.NetworkingConfig!.EndpointsConfig!), ["cinx-lab-net"]);
  assert.equal(h.NanoCpus, 1e9);
  assert.equal(h.Memory, 1024 * 1024 * 1024);
  assert.equal(h.MemorySwap, h.Memory);
  assert.equal(h.PidsLimit, 512);
  assert.deepEqual(h.CapDrop, ["ALL"]);
  assert.deepEqual(h.CapAdd, MACHINE_CAPS);
  assert.deepEqual([...MACHINE_CAPS].sort(), ["AUDIT_WRITE", "CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID", "KILL", "NET_BIND_SERVICE", "SETGID", "SETUID", "SYS_CHROOT"]);
  assert.equal(h.SecurityOpt, undefined, "no-new-privileges would break sudo");
  assert.equal(h.Init, true);
  assert.equal(h.ReadonlyRootfs, false);
  assert.equal(h.Privileged, false);
  assert.equal(h.Runtime, "runc");
  assert.deepEqual(h.StorageOpt, { size: "2048m" });
  assert.equal(machineCreateOptions(spec, "cinx-lab-net", false).HostConfig!.StorageOpt, undefined);
  assert.equal(o.Hostname, "lab-x");
  assert.deepEqual(o.Labels, { a: "b" });
});

test("a second START for the same session makes no second machine and re-reports READY", async () => {
  const { lab, rec, service } = make();
  await service.handle(START);
  await service.handle(START);
  assert.equal(lab.machines.length, 1);
  assert.deepEqual(rec.statuses(), ["STARTING:BOOTING", "STARTING:SETUP", "READY", "READY"]);
});

test("two STARTs at once for one session also make one machine", async () => {
  const { lab, service } = make();
  await Promise.all([service.handle(START), service.handle(START)]);
  assert.equal(lab.machines.length, 1);
});

test("a failing setup script reports FAILED with the script's last lines, removes the machine and frees the slot", async () => {
  const lab = new FakeLab((req) => (req.cmd[5] === "echo setting-up" ? { exitCode: 3, stdout: "E: Unable to locate package nginxx\n" } : undefined));
  const { rec, service } = make({ lab });
  await service.handle(START);
  assert.deepEqual(rec.statuses(), ["STARTING:BOOTING", "STARTING:SETUP", "FAILED:FAILED"]);
  assert.match(rec.updates.at(-1)!.detail!, /setup script failed \(exit 3\)[\s\S]*Unable to locate package nginxx/);
  assert.ok(rec.updates.at(-1)!.detail!.length <= 2048);
  assert.equal(lab.machines[0].removed, true);
  assert.equal(service.size, 0);
  assert.equal(service.view("sess-1"), null);
});

test("a setup that times out says so; a missing image and a bundle of the wrong kind are FAILED too, without a machine", async () => {
  const timeout = new FakeLab((req) => (req.cmd[5] === "echo setting-up" ? { exitCode: 124 } : undefined));
  const a = make({ lab: timeout });
  await a.service.handle(START);
  assert.match(a.rec.updates.at(-1)!.detail!, /timed out/);

  const noImage = new FakeLab();
  noImage.images.clear();
  const b = make({ lab: noImage });
  await b.service.handle(START);
  assert.match(b.rec.updates.at(-1)!.detail!, /images\/build\.sh/);
  assert.equal(noImage.machines.length, 0);

  const c = make({ bundle: { ...envBundle, kind: "CODE" } as never });
  await c.service.handle(START);
  assert.equal(c.rec.updates.at(-1)!.status, "FAILED");
});

test("over RUNNER_MAX_SESSIONS a START is FAILED and builds nothing", async () => {
  const { lab, rec, service } = make({ maxSessions: 1 });
  await service.handle(START);
  await service.handle({ ...START, sessionId: "sess-2" });
  assert.equal(lab.machines.length, 1);
  assert.deepEqual(rec.updates.at(-1), { ...rec.updates.at(-1)!, sessionId: "sess-2", status: "FAILED", endReason: "FAILED" });
});

test("STOP removes the machine and reports ENDED STOPPED; a STOP for an unknown session still reports it", async () => {
  const { lab, rec, service } = make();
  await service.handle(START);
  await service.handle({ sessionId: "sess-1", action: "STOP", requestedAt: START.requestedAt });
  assert.equal(lab.machines[0].removed, true);
  assert.equal(rec.updates.at(-1)!.status, "ENDED");
  assert.equal(rec.updates.at(-1)!.endReason, "STOPPED");
  assert.equal(service.view("sess-1"), null);
  assert.equal(service.endedReason("sess-1")?.reason, "STOPPED");
  await service.handle({ sessionId: "ghost", action: "STOP", requestedAt: START.requestedAt });
  assert.deepEqual(rec.updates.at(-1), { ...rec.updates.at(-1)!, sessionId: "ghost", status: "ENDED", endReason: "STOPPED" });
});

test("the session ends as EXPIRED when its minutes pass, even if the learner is active", async () => {
  mock.timers.enable({ apis: ["setTimeout", "Date"], now: T0 });
  const { lab, rec, service } = make();
  await service.handle({ ...START, minutes: 30 });
  service.socketOpened("sess-1");
  mock.timers.tick(29 * 60_000);
  await flush();
  assert.equal(service.view("sess-1") !== null, true);
  mock.timers.tick(60_000);
  await flush();
  assert.equal(rec.updates.at(-1)!.status, "ENDED");
  assert.equal(rec.updates.at(-1)!.endReason, "EXPIRED");
  assert.equal(lab.machines[0].removed, true);
});

test("idle: 15 quiet minutes end the session; typing, a write and an open socket each keep it", async () => {
  mock.timers.enable({ apis: ["setTimeout", "Date"], now: T0 });
  const { rec, service } = make();
  await service.handle({ ...START, minutes: 120 });
  mock.timers.tick(10 * 60_000);
  service.touch("sess-1");
  mock.timers.tick(10 * 60_000);
  await flush();
  assert.notEqual(rec.updates.at(-1)!.status, "ENDED", "20 minutes in, but typing at minute 10");
  // an open socket is activity, and its closing restarts the clock
  service.socketOpened("sess-1");
  mock.timers.tick(40 * 60_000);
  await flush();
  assert.notEqual(rec.updates.at(-1)!.status, "ENDED");
  service.socketClosed("sess-1");
  mock.timers.tick(14 * 60_000);
  await flush();
  assert.notEqual(rec.updates.at(-1)!.status, "ENDED");
  mock.timers.tick(61_000);
  await flush();
  assert.equal(rec.updates.at(-1)!.status, "ENDED");
  assert.equal(rec.updates.at(-1)!.endReason, "IDLE");
});

test("an instructor's test machine waits 30 idle minutes; a START's own idleMinutes wins", async () => {
  mock.timers.enable({ apis: ["setTimeout", "Date"], now: T0 });
  const author = make();
  await author.service.handle({ ...START, purpose: "AUTHOR" });
  assert.equal(author.lab.specs[0].labels[LABELS.purpose], "AUTHOR");
  assert.equal(author.service.view("sess-1")!.purpose, "AUTHOR");
  mock.timers.tick(29 * 60_000);
  await flush();
  assert.equal(author.rec.updates.at(-1)!.status, "READY");
  mock.timers.tick(2 * 60_000);
  await flush();
  assert.equal(author.rec.updates.at(-1)!.endReason, "IDLE");

  const short = make();
  await short.service.handle({ ...START, sessionId: "sess-2", idleMinutes: 5 });
  mock.timers.tick(6 * 60_000);
  await flush();
  assert.equal(short.rec.updates.at(-1)!.endReason, "IDLE");
});

test("listeners hear that a session ended, with the reason", async () => {
  const { service } = make();
  const heard: string[] = [];
  service.onEnded((id, reason) => heard.push(`${id}:${reason}`));
  await service.handle(START);
  await service.handle({ sessionId: "sess-1", action: "STOP", requestedAt: START.requestedAt });
  assert.deepEqual(heard, ["sess-1:STOPPED"]);
});

test("machineOf waits for a session that is still starting and answers null for none", async () => {
  const { service } = make();
  const starting = service.handle(START);
  const machine = await service.machineOf("sess-1");
  await starting;
  assert.ok(machine);
  assert.equal(await service.machineOf("nope"), null);
});

test("a throwaway machine is not a session, is labelled as a validation and is always removed", async () => {
  const { lab, service } = make({ maxSessions: 1 });
  await service.handle(START);
  await assert.rejects(service.withThrowaway("att-9", envBundle, async () => { throw new Error("boom"); }), /boom/);
  assert.equal(lab.machines.length, 2);
  assert.equal(lab.machines[1].removed, true);
  assert.equal(lab.specs[1].labels[LABELS.validation], "att-9");
  assert.equal(lab.specs[1].labels[LABELS.session], undefined);
  assert.equal(service.size, 1);
});

test("throwaway machines are bounded by RUNNER_MAX_VALIDATIONS", async () => {
  const lab = new FakeLab();
  const rec = recorder();
  const config = { ...labConfig, lab: { ...labConfig.lab, maxValidations: 1 } };
  const service = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => envBundle, publish: rec.publish, log: () => undefined });
  let running = 0;
  let peak = 0;
  const work = async () => {
    running++;
    peak = Math.max(peak, running);
    await flush();
    running--;
  };
  await Promise.all([service.withThrowaway("a", envBundle, work), service.withThrowaway("b", envBundle, work), service.withThrowaway("c", envBundle, work)]);
  assert.equal(peak, 1);
  assert.ok(lab.machines.every((m) => m.removed));
});

test("recovery: a ready machine is picked up with its timers, an expired one is removed and reported, a half-built or throwaway one is removed", async () => {
  mock.timers.enable({ apis: ["setTimeout", "Date"], now: T0 });
  const lab = new FakeLab();
  const alive = new FakeMachine("c-alive", (req) => (req.cmd[0] === "cat" ? { stdout: new Date(T0 + 20 * 60_000).toISOString() } : undefined));
  const expired = new FakeMachine("c-expired", (req) => (req.cmd[0] === "cat" ? { stdout: new Date(T0 - 60_000).toISOString() } : undefined));
  const half = new FakeMachine("c-half", (req) => (req.cmd[0] === "cat" ? { exitCode: 1 } : undefined));
  const check = new FakeMachine("c-check");
  const author = new FakeMachine("c-author", (req) => (req.cmd[0] === "cat" ? { stdout: new Date(T0 + 20 * 60_000).toISOString() } : undefined));
  for (const m of [alive, expired, half, check, author]) lab.attached.set(m.id, m);
  const base = { createdMs: T0 - 600_000, running: true, name: "x" };
  lab.listed = [
    { ...base, id: "c-alive", labels: { [LABELS.session]: "s-alive", [LABELS.idle]: "15", [LABELS.workDir]: "/home/learner/app", [LABELS.preview]: "3000" } },
    { ...base, id: "c-author", labels: { [LABELS.session]: "s-author", [LABELS.purpose]: "AUTHOR" } },
    { ...base, id: "c-expired", labels: { [LABELS.session]: "s-expired" } },
    { ...base, id: "c-half", labels: { [LABELS.session]: "s-half" } },
    { ...base, id: "c-check", labels: { [LABELS.validation]: "att-1" } },
  ];
  const { service, rec } = make({ lab });
  const updates = await service.recover();
  assert.deepEqual(updates.map((u) => `${u.sessionId}:${u.endReason}`), ["s-expired:EXPIRED"]);
  assert.equal(expired.removed && half.removed && check.removed, true);
  assert.equal(alive.removed, false);
  const view = service.view("s-alive")!;
  assert.equal(view.workDir, "/home/learner/app");
  assert.deepEqual(view.previewPorts, [3000], "a label written before phase E holds one port");
  assert.equal(view.purpose, "LEARN", "a machine without the purpose label is a learner's");
  assert.equal(view.expiresAt, new Date(T0 + 20 * 60_000).toISOString());
  assert.equal(service.view("s-author")!.purpose, "AUTHOR", "the purpose label is read back after a restart");
  // a restart gives a full idle window; nobody is connected, so IDLE comes before the 20 minutes are up
  mock.timers.tick(15 * 60_000 + 1);
  await flush();
  assert.equal(alive.removed, true);
  assert.equal(rec.updates.at(-1)!.endReason, "IDLE");
});

test("recovery removes a machine made on the old shared network, reports it ended, and sweeps orphan machine networks", async () => {
  const lab = new FakeLab();
  const old = new FakeMachine("c-old", (req) => (req.cmd[0] === "cat" ? { stdout: new Date(Date.now() + 20 * 60_000).toISOString() } : undefined));
  lab.attached.set(old.id, old);
  lab.listed = [{ id: "c-old", name: "x", createdMs: Date.now() - 1000, running: true, legacyNetwork: true, labels: { [LABELS.session]: "s-old" } }];
  const { service } = make({ lab });
  const updates = await service.recover();
  assert.deepEqual(updates.map((u) => `${u.sessionId}:${u.status}:${u.endReason}`), ["s-old:ENDED:FAILED"]);
  assert.equal(old.removed, true);
  assert.equal(service.view("s-old"), null);
  assert.equal(lab.sweeps, 1);
});

test("a failing network sweep does not stop recovery", async () => {
  const lab = new FakeLab();
  lab.sweepError = new Error("docker said no");
  const { service, logs } = make({ lab });
  assert.deepEqual(await service.recover(), []);
  assert.match(logs.join("\n"), /network sweep failed: docker said no/);
});

test("a recovery that cannot reach Docker starts with no sessions and does not throw", async () => {
  const lab = new FakeLab();
  lab.list = async () => {
    throw new Error("no socket");
  };
  const { service, logs } = make({ lab });
  assert.deepEqual(await service.recover(), []);
  assert.match(logs.join("\n"), /recovery skipped/);
});

test("session messages are checked against the contract: required fields, ranges, no extras", () => {
  const body = (o: object) => Buffer.from(JSON.stringify(o));
  assert.equal(parseSessionRequest(body(START)).minutes, 60);
  assert.equal(parseSessionRequest(body({ sessionId: "s", action: "STOP", requestedAt: "2026-11-15T10:00:00Z" })).action, "STOP");
  const bad: [string, unknown][] = [
    ["not json", "{"],
    ["an array", []],
    ["no sessionId", { ...START, sessionId: "" }],
    ["unknown action", { ...START, action: "PAUSE" }],
    ["extra field", { ...START, extra: 1 }],
    ["bad date", { ...START, requestedAt: "yesterday" }],
    ["START without release", { ...START, releaseId: undefined }],
    ["minutes over 120", { ...START, minutes: 121 }],
    ["minutes zero", { ...START, minutes: 0 }],
    ["minutes missing", { ...START, minutes: undefined }],
    ["bad purpose", { ...START, purpose: "PLAY" }],
    ["idle over 60", { ...START, idleMinutes: 61 }],
  ];
  for (const [name, o] of bad) assert.throws(() => parseSessionRequest(typeof o === "string" ? Buffer.from(o) : body(o as object)), MalformedMessage, name);
});

test("a delivery is acked after the request is handled, a malformed one is nacked without requeue, a publishing failure requeues", async () => {
  const calls: string[] = [];
  const io = { ack: () => calls.push("ack"), nack: (requeue: boolean) => calls.push(`nack:${requeue}`) };
  const ok = { service: { handle: async () => undefined }, log: () => undefined };
  assert.equal(await processSessionDelivery(Buffer.from(JSON.stringify(START)), io, ok), "acked");
  assert.equal(await processSessionDelivery(Buffer.from("{}"), io, ok), "rejected");
  const failing = { service: { handle: async () => { throw new Error("broker down"); } }, log: () => undefined, sleep: async () => undefined };
  assert.equal(await processSessionDelivery(Buffer.from(JSON.stringify(START)), io, failing), "requeued");
  assert.deepEqual(calls, ["ack", "nack:false", "nack:true"]);
});

test("the session queue is the contract's: both routing keys on learning's exchange, its own dead-letter queue on dlx", async () => {
  const { SESSION_QUEUE, declareQueue } = await import("../src/amqp.ts");
  const calls: unknown[][] = [];
  await declareQueue(
    { assertExchange: async (...a) => void calls.push(["exchange", ...a]), assertQueue: async (...a) => void calls.push(["queue", ...a]), bindQueue: async (...a) => void calls.push(["bind", ...a]) },
    SESSION_QUEUE,
  );
  assert.deepEqual(calls.slice(2), [
    ["queue", "runner.lab-session.dlq", { durable: true }],
    ["bind", "runner.lab-session.dlq", "dlx.exchange", "runner.lab-session.dlq"],
    ["queue", "runner.lab-session.queue", { durable: true, arguments: { "x-dead-letter-exchange": "dlx.exchange", "x-dead-letter-routing-key": "runner.lab-session.dlq" } }],
    ["bind", "runner.lab-session.queue", "learning.events.exchange", "learning.lab.session.requested"],
    ["bind", "runner.lab-session.queue", "learning.events.exchange", "learning.lab.session-run.requested"],
  ]);
});
