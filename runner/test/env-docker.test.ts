import assert from "node:assert/strict";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { test } from "node:test";
import Docker from "dockerode";
import { runEnvironmentJob } from "../src/envcheck.ts";
import { runFsOperation } from "../src/files.ts";
import { runScriptStreaming } from "../src/scripts.ts";
import { LABELS } from "../src/labmachine.ts";
import { DockerodeLab } from "../src/labdocker.ts";
import { handlePreview } from "../src/preview.ts";
import { SessionService, type SessionUpdate } from "../src/session.ts";
import { signTicket } from "../src/ticket.ts";
import type { EnvironmentBundle } from "../src/types.ts";
import { envCatalog, envJob } from "./lab-fixtures.ts";
import { testConfig } from "./fixtures.ts";

/** Real Docker, opt-in: `RUNNER_DOCKER_TESTS=1 pnpm test:docker`, after `images/build.sh env` (the five lab machines and the proxy). */
const skip = process.env.RUNNER_DOCKER_TESTS ? false : "set RUNNER_DOCKER_TESTS=1 to run the tests that need Docker and the lab images";
const T = { skip, timeout: 600_000 };

const config = { ...testConfig, docker: { ...testConfig.docker, socketPath: process.env.DOCKER_SOCKET_PATH ?? "/var/run/docker.sock" } };
const lab = DockerodeLab.fromSocket(config, () => undefined);
const updates: SessionUpdate[] = [];
const bundleFor = (imageId: string, setupScript: string, previewPort: number | null = null): EnvironmentBundle => ({
  releaseId: "rel-1",
  lessonId: "les-1",
  contentHash: `hash-${imageId}-${setupScript.length}`,
  kind: "ENVIRONMENT",
  environment: { imageId, profile: "ROOT", setupScript, workDir: "/home/learner/lab", previewPort },
  steps: [
    { id: "s1", checkScript: 'test -f /home/learner/lab/hello.txt || { echo "hello.txt is missing"; exit 1; }', solveScript: "echo hi > /home/learner/lab/hello.txt" },
    { id: "s2", checkScript: "test -f /tmp/marker || exit 1", solveScript: "touch /tmp/marker" },
  ],
});
let current = bundleFor("ubuntu-base", "echo done > /tmp/setup-done");
const service = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => current, publish: async (u) => void updates.push(u), log: () => undefined });
const start = (id: string, minutes = 5) => service.handle({ sessionId: id, action: "START", lessonId: "les-1", releaseId: "rel-1", contentHash: "h", minutes, requestedAt: new Date().toISOString() });
const job = (over: object = {}) => ({ ...envJob, ...over }) as typeof envJob;
const sh = async (id: string, script: string, user = "learner", timeoutMs = 60_000) => {
  const machine = (await service.machineOf(id))!;
  return machine.exec({ cmd: ["bash", "-lc", script], user, timeoutMs, stdoutLimit: 65536, stderrLimit: 4096 });
};
const containers = async () => (await lab.list()).filter((c) => c.labels[LABELS.session]);

test("a ubuntu-base session: setup as root, a check fails then passes, the network is closed except the proxy, files as learner, STOP removes it", T, async () => {
  await start("docker-sess-1");
  assert.deepEqual(updates.map((u) => `${u.status}${u.stage ? `:${u.stage}` : ""}`), ["STARTING:BOOTING", "STARTING:SETUP", "READY"]);
  assert.ok(updates.at(-1)!.expiresAt);
  assert.equal((await containers()).filter((c) => c.labels[LABELS.session] === "docker-sess-1").length, 1);
  await start("docker-sess-1");
  assert.equal((await containers()).filter((c) => c.labels[LABELS.session] === "docker-sess-1").length, 1, "a second START makes no second machine");

  assert.equal((await sh("docker-sess-1", "id -un && sudo -n id -un && pwd && stat -c %U /tmp/setup-done")).stdout.trim(), "learner\nroot\n/home/learner/lab\nroot");

  // a fresh machine fails the check, with the script's stdout as the message
  const before = await runEnvironmentJob(job({ sessionId: "docker-sess-1" }), { sessions: service, catalog: envCatalog, bundle: async () => current });
  assert.equal(before.outcome, "OK");
  assert.deepEqual(before.steps!.map((s) => [s.stepId, s.passed, s.message]), [["s1", false, "hello.txt is missing"], ["s2", false, null]]);

  // the learner writes the file through the file API, as learner
  const wrote = await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "write", path: "/home/learner/lab/hello.txt", content: "hi héllo\n" });
  assert.deepEqual(wrote, { ok: true });
  assert.equal((await sh("docker-sess-1", "stat -c %U /home/learner/lab/hello.txt")).stdout.trim(), "learner");
  const read = await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "read", path: "/home/learner/lab/hello.txt" });
  assert.deepEqual(read, { ok: true, content: "hi héllo\n", writable: true });
  const listed = await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "list", path: "/home/learner/lab" });
  assert.ok(listed.ok && listed.entries!.some((e) => e.name === "hello.txt" && !e.dir && e.writable));
  assert.deepEqual(await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "read", path: "/root/.bashrc" }), { ok: false, error: "OUTSIDE" });
  assert.deepEqual(await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "read", path: "/home/learner/nope" }), { ok: false, error: "NOT_FOUND" });
  await sh("docker-sess-1", "sudo touch /home/learner/lab/rootfile && sudo chmod 600 /home/learner/lab/rootfile");
  assert.deepEqual(await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "read", path: "/home/learner/lab/rootfile" }), { ok: false, error: "DENIED" });
  await sh("docker-sess-1", "head -c 100 /dev/urandom > /home/learner/lab/blob.bin");
  assert.deepEqual(await runFsOperation((await service.machineOf("docker-sess-1"))!, { op: "read", path: "/home/learner/lab/blob.bin" }), { ok: false, error: "BINARY" });

  await sh("docker-sess-1", "touch /tmp/marker", "root");
  const after = await runEnvironmentJob(job({ sessionId: "docker-sess-1" }), { sessions: service, catalog: envCatalog, bundle: async () => current });
  assert.deepEqual(after.steps!.map((s) => [s.stepId, s.passed]), [["s1", true], ["s2", true]]);

  // the machine has no way out but the proxy
  const direct = await sh("docker-sess-1", "curl -sS -m 10 https://example.com");
  assert.notEqual(direct.exitCode, 0, `example.com must fail: ${direct.stdout.slice(0, 100)}`);
  const noProxy = await sh("docker-sess-1", "unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY; curl -sS -m 8 -I https://registry.npmjs.org");
  assert.notEqual(noProxy.exitCode, 0, "no route out without the proxy");
  const npm = await sh("docker-sess-1", "curl -sS -m 30 -I https://registry.npmjs.org");
  assert.equal(npm.exitCode, 0, npm.stderr);
  assert.match(npm.stdout, /^HTTP\/[\d.]+ 200/);
  const metadata = await sh("docker-sess-1", "curl -sS -m 8 -o /dev/null -w '%{http_code}' http://169.254.169.254/latest/meta-data/");
  assert.equal(metadata.stdout.trim(), "403");
  const apt = await sh("docker-sess-1", "sudo apt-get update 2>&1 | tail -3", "learner", 120_000);
  assert.match(apt.stdout, /Fetched|Reading package lists/);

  // limits
  const limits = await sh("docker-sess-1", "cat /sys/fs/cgroup/pids.max /sys/fs/cgroup/memory.max; nproc");
  assert.match(limits.stdout, /^512\n1073741824\n/);

  // a terminal on a pty as learner
  const machine = (await service.machineOf("docker-sess-1"))!;
  const term = await machine.openTerminal({ user: "learner", cwd: "/home/learner/lab", cols: 100, rows: 30 });
  let out = "";
  term.onData((c) => (out += c.toString()));
  term.write("echo $((6*7)) $(whoami) $TERM\n");
  for (let i = 0; i < 50 && !out.includes("42 learner xterm-256color"); i++) await new Promise((r) => setTimeout(r, 100));
  assert.ok(out.includes("42 learner xterm-256color"), out);
  term.close();

  await service.handle({ sessionId: "docker-sess-1", action: "STOP", requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.endReason, "STOPPED");
  assert.equal((await containers()).filter((c) => c.labels[LABELS.session] === "docker-sess-1").length, 0, "the machine is removed");
});

test("the instructor's check on a throwaway machine: every check fails first, passes after the solves; the machine is removed", T, async () => {
  const result = await runEnvironmentJob(job({ purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined, attemptId: "docker-check-1", limits: { ...envJob.limits, timeLimitMs: 600_000 } }), {
    sessions: service,
    catalog: envCatalog,
    bundle: async () => current,
  });
  assert.equal(result.outcome, "OK", JSON.stringify(result));
  const check = result.environmentCheck!;
  assert.equal(check.setupOk, true);
  assert.deepEqual(check.steps.map((s) => [s.stepId, s.before, s.solveOk, s.after]), [["s1", false, true, true], ["s2", false, true, true]]);
  assert.equal(check.steps[0].beforeMessage, "hello.txt is missing");
  assert.equal((await lab.list()).filter((c) => c.labels[LABELS.validation] === "docker-check-1").length, 0);
});

test("a failing setup is FAILED with its output and leaves no machine", T, async () => {
  const before = updates.length;
  current = bundleFor("ubuntu-base", "echo about-to-fail; exit 7");
  await start("docker-sess-fail");
  const last = updates.at(-1)!;
  assert.equal(updates.length - before, 3);
  assert.equal(last.status, "FAILED");
  assert.match(last.detail!, /exit 7[\s\S]*about-to-fail/);
  assert.equal((await containers()).filter((c) => c.labels[LABELS.session] === "docker-sess-fail").length, 0);
});

test("the preview reaches a server in the machine through the proxy's runner port, and a machine cannot use that port", T, async () => {
  current = bundleFor(
    "ubuntu-python",
    "cd /home/learner/lab && echo '<h1>preview ok</h1>' > index.html && chown learner:learner index.html && su learner -c 'nohup python3 -m http.server 8080 >/tmp/http.log 2>&1 </dev/null &'; sleep 2",
    8080,
  );
  await start("docker-sess-preview");
  assert.equal(updates.at(-1)!.status, "READY", updates.at(-1)!.detail ?? "");
  const secret = config.lab.ticketSecret;
  const ticket = signTicket(secret, { sid: "docker-sess-preview", uid: "u", p: "preview", exp: Math.floor(Date.now() / 1000) + 600, n: "n" });
  const front = createServer((req, res) => {
    if (!handlePreview(req, res, { sessions: service, secret, via: "proxy", proxyHost: config.lab.previewProxyHost, proxyPort: config.lab.previewProxyPort, log: () => undefined })) res.writeHead(404).end();
  });
  await new Promise<void>((r) => front.listen(0, "127.0.0.1", r));
  try {
    const port = (front.address() as AddressInfo).port;
    const res = await fetch(`http://127.0.0.1:${port}/preview/docker-sess-preview/${ticket}/`);
    assert.equal(res.status, 200);
    assert.match(await res.text(), /preview ok/);
    assert.equal(res.headers.get("referrer-policy"), "unsafe-url");
    const ip = (await (await service.machineOf("docker-sess-preview"))!.address())!;
    const own = await sh("docker-sess-preview", `curl -sS -m 8 -o /dev/null -w '%{http_code}' -x http://lab-proxy:3129 http://${ip}:8080/`);
    assert.equal(own.stdout.trim(), "403", "a machine may not use the runner's port");
    const via3128 = await sh("docker-sess-preview", `curl -sS -m 8 -o /dev/null -w '%{http_code}' -x http://lab-proxy:3128 http://${ip}:8080/`);
    assert.equal(via3128.stdout.trim(), "403", "the lab subnet is not reachable through the egress port");
    const py = await sh("docker-sess-preview", "python3 --version && pip --version | cut -c1-20");
    assert.match(py.stdout, /Python 3\.12/);
  } finally {
    front.close();
    await service.handle({ sessionId: "docker-sess-preview", action: "STOP", requestedAt: new Date().toISOString() });
  }
});

test("two machines cannot reach each other, directly or through the proxy, and both still reach the registry through it; the networks go with the machines", T, async () => {
  const docker = new Docker({ socketPath: config.docker.socketPath });
  const machineNets = async () => (await docker.listNetworks({ filters: { label: ["cinx.runner.lab.machine"] } })).map((n) => n.Name);
  const netsBefore = await machineNets();
  current = bundleFor("ubuntu-python", "cd /home/learner/lab && echo '<h1>who</h1>' > index.html && chown learner:learner index.html && su learner -c 'nohup python3 -m http.server 8080 >/tmp/http.log 2>&1 </dev/null &'; sleep 2");
  await start("docker-iso-a");
  await start("docker-iso-b");
  try {
    assert.equal(updates.at(-1)!.status, "READY", updates.at(-1)!.detail ?? "");
    const ipA = (await (await service.machineOf("docker-iso-a"))!.address())!;
    const ipB = (await (await service.machineOf("docker-iso-b"))!.address())!;
    assert.notEqual(ipA, ipB);
    assert.match(ipA, /^10\.213\./, "addresses come from the dedicated pool");
    assert.equal((await machineNets()).length - netsBefore.length, 2, "one network per machine");
    const nets = await Promise.all((await machineNets()).filter((n) => !netsBefore.includes(n)).map((n) => docker.getNetwork(n).inspect()));
    assert.ok(nets.every((n) => n.Internal && Object.keys(n.Containers ?? {}).length === 2), "each network is internal and holds one machine and the proxy");

    const own = await sh("docker-iso-a", "curl -sS -m 8 --noproxy '*' -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/");
    assert.equal(own.stdout.trim(), "200", "A's own server answers A");
    const direct = await sh("docker-iso-b", `curl -sS -m 5 --noproxy '*' -o /dev/null -w '%{http_code}' http://${ipA}:8080/`);
    assert.notEqual(direct.exitCode, 0, `B must not reach A directly: ${direct.stdout}`);
    const viaEgress = await sh("docker-iso-b", `curl -sS -m 8 -o /dev/null -w '%{http_code}' -x http://lab-proxy:3128 http://${ipA}:8080/`);
    assert.equal(viaEgress.stdout.trim(), "403", "nor through the egress port");
    const viaRunnerPort = await sh("docker-iso-b", `curl -sS -m 8 -o /dev/null -w '%{http_code}' -x http://lab-proxy:3129 http://${ipA}:8080/`);
    assert.equal(viaRunnerPort.stdout.trim(), "403", "nor through the runner's port");
    for (const id of ["docker-iso-a", "docker-iso-b"]) {
      const npm = await sh(id, "curl -sS -m 30 -I https://registry.npmjs.org");
      assert.equal(npm.exitCode, 0, `${id}: ${npm.stderr}`);
      assert.match(npm.stdout, /^HTTP\/[\d.]+ 200/);
    }
  } finally {
    for (const id of ["docker-iso-a", "docker-iso-b"]) await service.handle({ sessionId: id, action: "STOP", requestedAt: new Date().toISOString() });
  }
  assert.deepEqual(await machineNets(), netsBefore, "the machines' networks are removed with them");
});

test("a streamed script reaches the caller while it runs, stdout and stderr in order, with its exit code", T, async () => {
  current = bundleFor("ubuntu-base", "");
  await start("docker-stream");
  try {
    const machine = (await service.machineOf("docker-stream"))!;
    const seen: [number, string][] = [];
    const t0 = performance.now();
    const res = await runScriptStreaming(machine, "echo first; sleep 2; echo second >&2; exit 3", { timeoutSec: 20, headChars: 500, cwd: "/home/learner/lab", onText: (t) => seen.push([performance.now() - t0, t]) });
    assert.equal(res.exitCode, 3);
    assert.equal(res.head, "first\nsecond\n");
    assert.equal(seen.map(([, t]) => t).join(""), "first\nsecond\n");
    assert.ok(seen[0][0] < 1500, `the first line arrives long before the script ends (${seen[0][0]}ms)`);
    assert.ok(res.elapsedMs >= 2000);
    const slow = await runScriptStreaming(machine, "echo started; sleep 30", { timeoutSec: 2, headChars: 500, onText: () => undefined });
    assert.equal(slow.timedOut, true);
    assert.equal(slow.head, "started\n");
  } finally {
    await service.handle({ sessionId: "docker-stream", action: "STOP", requestedAt: new Date().toISOString() });
  }
});

const TOOLS: [string, string, RegExp][] = [
  ["ubuntu-node", "node -v && pnpm -v && npm config get https-proxy", /^v22\.[\s\S]*\d+\.\d+\.\d+\nhttp:\/\/lab-proxy:3128/],
  ["ubuntu-java", "java -version 2>&1 | head -1 && mvn -v | head -1 && grep -c lab-proxy ~/.m2/settings.xml", /openjdk version "21[\s\S]*Apache Maven 3\.[\s\S]*\n2\n$/],
  ["ubuntu-postgres", "psql -tAc 'select 1+1' && psql -tAc 'select current_user' && pg_lsclusters | tail -1 | cut -c1-30", /^2\nlearner\n16/],
  ["ubuntu-base", "git config --system http.proxy && cat /etc/pip.conf | tail -1 && cat /etc/apt/apt.conf.d/99lab-proxy | head -1 && vim --version | head -1 | cut -c1-8 && gcc --version | head -1 | cut -c1-12", /http:\/\/lab-proxy:3128\nproxy = http:\/\/lab-proxy:3128\nAcquire::http::Proxy "http:\/\/lab-proxy:3128";\nVIM - Vi\ngcc \(Ubuntu/],
];
for (const [image, script, expected] of TOOLS) {
  test(`${image}: its tools are there, as learner, with the proxy configured`, T, async () => {
    current = bundleFor(image, "");
    const id = `docker-tools-${image}`;
    await start(id);
    assert.equal(updates.at(-1)!.status, "READY", updates.at(-1)!.detail ?? "");
    try {
      const res = await sh(id, script);
      assert.match(res.stdout, expected, `${res.stdout}\n${res.stderr}`);
    } finally {
      await service.handle({ sessionId: id, action: "STOP", requestedAt: new Date().toISOString() });
    }
  });
}
