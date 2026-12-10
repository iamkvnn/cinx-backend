import assert from "node:assert/strict";
import { before, test } from "node:test";
import Docker from "dockerode";
import { runEnvironmentJob } from "../src/envcheck.ts";
import { DockerodeLab } from "../src/labdocker.ts";
import { LABELS, RECIPE_REPO } from "../src/labmachine.ts";
import { SessionService, type SessionUpdate } from "../src/session.ts";
import type { EnvironmentBundle } from "../src/types.ts";
import { envCatalog, envJob } from "./lab-fixtures.ts";
import { testConfig } from "./fixtures.ts";

/** Real Docker, opt-in: `RUNNER_DOCKER_TESTS=1 pnpm test:docker`, after `images/build.sh env`. The first start builds a recipe image through the proxy (apt install nginx). */
const skip = process.env.RUNNER_DOCKER_TESTS ? false : "set RUNNER_DOCKER_TESTS=1 to run the tests that need Docker and the lab images";
const T = { skip, timeout: 900_000 };

const socketPath = process.env.DOCKER_SOCKET_PATH ?? "/var/run/docker.sock";
const config = { ...testConfig, docker: { ...testConfig.docker, socketPath }, lab: { ...testConfig.lab, allowRootOnRunc: false } };
const docker = new Docker({ socketPath });
const logs: string[] = [];
const lab = DockerodeLab.fromSocket(config, (m) => logs.push(m));
const updates: SessionUpdate[] = [];
const recipe = { packages: [], services: [{ id: "nginx", learnerEditable: true }], files: [{ path: "index.html", content: "hello recipe\n", executable: false }], learnerScript: "echo built-by-learner > /home/learner/lab/learner-script.txt" };
const bundle: EnvironmentBundle = {
  releaseId: "rel-d2",
  lessonId: "les-d2",
  contentHash: "hash-d2",
  kind: "ENVIRONMENT",
  environment: { imageId: "ubuntu-base", profile: "STANDARD", recipe, setupScript: "", workDir: "/home/learner/lab", previewPort: 80 },
  steps: [
    { id: "who", checkScript: '[ "$(id -un)" = checker ] && ! touch /home/learner/lab/by-checker 2>/dev/null && echo "$(id -un)"', solveScript: "true" },
    { id: "served", checkScript: "curl -fsS http://localhost/ | grep -q 'solved page'", solveScript: "echo 'solved page' > /var/www/html/index.html && labctl status nginx" },
  ],
};
const service = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => bundle, publish: async (u) => void updates.push(u), log: (m) => logs.push(m) });
const start = (id: string, minutes = 10) => service.handle({ sessionId: id, action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes, requestedAt: new Date().toISOString() });
const stop = (id: string) => service.handle({ sessionId: id, action: "STOP", requestedAt: new Date().toISOString() });
const sh = async (id: string, script: string, user = "learner", timeoutMs = 60_000) => (await (await service.machineOf(id))!.exec({ cmd: ["bash", "-c", script], user, timeoutMs, stdoutLimit: 65536, stderrLimit: 4096 }));
// a clean slate: machines of an interrupted run, and the cached recipe images, so the first start really builds
before(async () => {
  if (skip) return;
  for (const c of await docker.listContainers({ all: true, filters: { name: ["cinx-lab-d2-", "cinx-lab-build-"] } })) await docker.getContainer(c.Id).remove({ force: true, v: true }).catch(() => undefined);
  await lab.sweepNetworks();
  for (const img of await lab.listRecipeImages()) if (!img.inUse) await lab.removeImage(img.id).catch(() => undefined);
});
const stages = (from: number) => updates.slice(from).map((u) => `${u.status}${u.stage ? `:${u.stage}` : ""}`);

test("a STANDARD machine from a recipe {nginx, index.html}: the image is built once, and nobody in it can become root", T, async () => {
  const before = updates.length;
  const t0 = Date.now();
  await start("d2-a");
  const firstMs = Date.now() - t0;
  console.log(`recipe image first start (build): ${(firstMs / 1000).toFixed(1)}s`);
  assert.equal(updates.at(-1)!.status, "READY", JSON.stringify(updates.at(-1)));
  assert.ok(stages(before).includes("STARTING:PULLING"), "the build shows as PULLING");
  const images = (await docker.listImages({ filters: { reference: [RECIPE_REPO] } })).filter((i) => i.RepoTags?.some((t) => t.startsWith(`${RECIPE_REPO}:`)));
  assert.equal(images.length >= 1, true);
  const sizeOf = async (id: string) => (await docker.listImages()).find((i) => i.Id === id)?.Size ?? 0;
  const baseSize = await sizeOf((await docker.getImage("cinx-lab-env-ubuntu-base:1").inspect()).Id);
  const mineSize = await sizeOf((await docker.getContainer((await service.machineOf("d2-a"))!.id).inspect()).Image);
  console.log(`recipe image size: ${((mineSize - baseSize) / 1e6).toFixed(0)} MB on top of the base (${(mineSize / 1e6).toFixed(0)} MB total)`);

  // the machine as the learner sees it
  const who = await sh("d2-a", "id -un; id -u; cat /home/learner/lab/index.html /home/learner/lab/learner-script.txt; stat -c '%U' /home/learner/lab/index.html");
  assert.equal(who.stdout, "learner\n1000\nhello recipe\nbuilt-by-learner\nlearner\n", who.stderr);
  const flags = await sh("d2-a", "grep -E '^(NoNewPrivs|CapEff|CapPrm|CapBnd)' /proc/self/status");
  assert.match(flags.stdout, /NoNewPrivs:\s+1/);
  assert.match(flags.stdout, /CapEff:\s+0{16}/);
  assert.match(flags.stdout, /CapPrm:\s+0{16}/);
  // the container holds exactly the union of nginx's capabilities
  const inspected = await docker.getContainer((await service.machineOf("d2-a"))!.id).inspect();
  assert.deepEqual(inspected.HostConfig.CapDrop, ["ALL"]);
  assert.deepEqual([...inspected.HostConfig.CapAdd!].sort(), ["NET_BIND_SERVICE", "SETGID", "SETUID"], "no CHOWN, DAC_OVERRIDE or FOWNER: no root process can override file permissions");
  assert.deepEqual(inspected.HostConfig.SecurityOpt, ["no-new-privileges"]);

  // no way to root: sudo, su, a setuid-root binary, the sudoers file
  const sudo = await sh("d2-a", "sudo -n id -u");
  assert.notEqual(sudo.exitCode, 0);
  assert.doesNotMatch(sudo.stdout, /^0$/m);
  assert.deepEqual((await sh("d2-a", "ls /etc/sudoers.d; test ! -e /etc/sudoers.d/learner && echo none; id -nG")).stdout.trim().split("\n").slice(-2), ["none", "learner"]);
  const su = await sh("d2-a", "echo '' | su -c 'id -u' root 2>&1; echo exit=$?");
  assert.doesNotMatch(su.stdout, /^0$/m);
  assert.match(su.stdout, /exit=[1-9]/);
  await sh("d2-a", "cp /bin/bash /usr/local/bin/rootbash && chmod 4755 /usr/local/bin/rootbash", "root");
  const setuid = await sh("d2-a", "/usr/local/bin/rootbash -p -c 'id -u; id -un'");
  assert.equal(setuid.stdout, "1000\nlearner\n", "no-new-privileges: the setuid bit raises no one");
  assert.equal((await sh("d2-a", "touch /etc/probe 2>&1; echo $?")).stdout.trim().split("\n").at(-1), "1", "the learner cannot write system files");
  const ps = await sh("d2-a", "ps -eo user=,comm= | sort -u");
  assert.equal((await sh("d2-a", "ps -o user= -C nginx | sort -u")).stdout, "www-data\n", "master and workers all run as www-data: nginx never runs as root");
  assert.match((await sh("d2-a", "ps -o user=,args= -C nginx | grep master")).stdout, /^www-data\s+nginx: master/);
  assert.equal((await sh("d2-a", "curl -fsS -o /dev/null -w '%{http_code}' http://127.0.0.1:80/")).stdout, "200", "and still listens on 80, through the ambient NET_BIND_SERVICE");
  assert.match(ps.stdout, /^root\s+socat$/m);
  assert.doesNotMatch(ps.stdout, /^root\s+(nginx|redis-server|postgres)$/m, "no service runs as root");

  // the page the recipe's service serves, before any edit
  assert.match((await sh("d2-a", "curl -fsS http://localhost/")).stdout, /nginx/i);
  // labctl status, and a verb or service the supervisor does not know
  assert.match((await sh("d2-a", "labctl status nginx")).stdout, /nginx: running/);
  assert.equal((await sh("d2-a", "labctl stop nginx")).exitCode, 2);
  assert.equal((await sh("d2-a", "labctl reload mysql")).exitCode, 2);
  // the socket answers only the three verbs even when spoken to directly
  const raw = await sh("d2-a", "printf 'reload nginx; id\\n' | socat -t 5 - UNIX-CONNECT:/run/lab/labctl.sock");
  assert.match(raw.stdout, /^2\nlabctl: refused/);
  assert.equal((await sh("d2-a", "ls -ld /run/lab | cut -c1-10; ls -l /usr/local/lib/lab/handler | cut -c1-10")).stdout, "drwxr-x---\n-rwxr-xr-x\n");
  assert.notEqual((await sh("d2-a", "echo x >> /usr/local/lib/lab/svc/nginx/reload")).exitCode, 0, "the supervisor's service scripts are not the learner's");
});

test("labctl reload nginx: works after the learner edits the site config; a broken config returns nginx -t's error and nginx keeps serving", T, async () => {
  // the machine of the previous test is still running
  const learnerEdit = await sh("d2-a", "sed -i 's#root /var/www/html;#root /home/learner/lab;#' /etc/nginx/sites-available/default && grep -c 'root /home/learner/lab;' /etc/nginx/sites-available/default");
  assert.equal(learnerEdit.stdout.trim(), "1", learnerEdit.stderr);
  const reload = await sh("d2-a", "labctl reload nginx");
  assert.equal(reload.exitCode, 0, reload.stdout + reload.stderr);
  assert.match(reload.stdout, /syntax is ok/);
  assert.match(reload.stdout, /reload nginx done/);
  assert.equal((await sh("d2-a", "curl -fsS http://localhost/")).stdout, "hello recipe\n", "the new root serves the recipe's file");

  await sh("d2-a", "cp /etc/nginx/sites-available/default /tmp/good.conf && echo 'bogus_directive on;' >> /etc/nginx/sites-available/default");
  const broken = await sh("d2-a", "labctl reload nginx");
  assert.equal(broken.exitCode, 1, broken.stdout);
  assert.match(broken.stdout, /unknown directive "bogus_directive"/);
  assert.match(broken.stdout, /configuration test failed.*keeps running as it was/s);
  assert.equal((await sh("d2-a", "curl -fsS http://localhost/")).stdout, "hello recipe\n", "nginx keeps serving the last good configuration");
  const restart = await sh("d2-a", "labctl restart nginx");
  assert.equal(restart.exitCode, 1, "restart tests first too, so a broken config never takes the service down");
  assert.equal((await sh("d2-a", "labctl status nginx")).exitCode, 0);

  await sh("d2-a", "cp /tmp/good.conf /etc/nginx/sites-available/default");
  const restarted = await sh("d2-a", "labctl restart nginx");
  assert.equal(restarted.exitCode, 0, restarted.stdout);
  assert.equal((await sh("d2-a", "curl -fsS http://localhost/")).stdout, "hello recipe\n");
});

test("checks run as checker (no caps, cannot write the learner's files), and the learner cannot edit or delete what a check reads from the supervisor", T, async () => {
  const res = await runEnvironmentJob({ ...envJob, sessionId: "d2-a" }, { sessions: service, catalog: envCatalog, bundle: async () => bundle });
  assert.equal(res.outcome, "OK");
  assert.deepEqual(res.steps!.map((s) => [s.stepId, s.passed, s.message]), [["who", true, "checker"], ["served", false, null]]);
  const caps = await (await service.machineOf("d2-a"))!.exec({ cmd: ["bash", "-c", "grep CapEff /proc/self/status; id -un"], user: "checker", timeoutMs: 20_000, stdoutLimit: 4096, stderrLimit: 1024 });
  assert.match(caps.stdout, /CapEff:\s+0{16}\nchecker/);
  assert.notEqual((await (await service.machineOf("d2-a"))!.exec({ cmd: ["bash", "-c", "ls /run/lab"], user: "checker", timeoutMs: 20_000, stdoutLimit: 4096, stderrLimit: 1024 })).exitCode, 0, "checker cannot reach the labctl socket");
  await stop("d2-a");
  assert.equal((await lab.list()).filter((c) => c.labels[LABELS.session] === "d2-a").length, 0);
});

test("the recipe image is reused by key: a second start does not rebuild, and the instructor's check runs solves as learner with labctl", T, async () => {
  const before = updates.length;
  const built = logs.filter((l) => l.startsWith("built recipe image")).length;
  const t0 = Date.now();
  await start("d2-b");
  console.log(`recipe image reused: start in ${((Date.now() - t0) / 1000).toFixed(1)}s`);
  assert.deepEqual(stages(before), ["STARTING:BOOTING", "STARTING:SETUP", "READY"], "no PULLING: the image is cached");
  assert.equal(logs.filter((l) => l.startsWith("built recipe image")).length, built);
  assert.equal((await sh("d2-b", "cat /home/learner/lab/index.html")).stdout, "hello recipe\n");
  await stop("d2-b");

  const res = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined, attemptId: "d2-check", limits: { ...envJob.limits, timeLimitMs: 600_000 } }, { sessions: service, catalog: envCatalog, bundle: async () => bundle });
  assert.equal(res.outcome, "OK", JSON.stringify(res));
  const check = res.environmentCheck!;
  assert.equal(check.setupOk, true);
  assert.deepEqual(check.steps.map((s) => [s.stepId, s.before, s.solveOk, s.after]), [["who", true, true, true], ["served", false, true, true]], JSON.stringify(check));
  assert.match(check.steps[1].solveLog!, /nginx: running/, "the solve script ran as learner and reached labctl");
  assert.equal(logs.filter((l) => l.startsWith("built recipe image")).length, built, "the throwaway machine reused it too");
});

test("concurrent starts of one new recipe wait for a single build", T, async () => {
  const other: EnvironmentBundle = { ...bundle, environment: { ...bundle.environment, recipe: { ...recipe, packages: ["jq"], learnerScript: "" } } };
  const svc = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => other, publish: async () => undefined, log: (m) => logs.push(m) });
  const built = logs.filter((l) => l.startsWith("built recipe image")).length;
  const t0 = Date.now();
  await Promise.all(["d2-c1", "d2-c2"].map((id) => svc.handle({ sessionId: id, action: "START", lessonId: "l", releaseId: "r", contentHash: "h2", minutes: 5, requestedAt: new Date().toISOString() })));
  console.log(`second recipe (jq added), two concurrent starts: ${((Date.now() - t0) / 1000).toFixed(1)}s`);
  assert.equal(logs.filter((l) => l.startsWith("built recipe image")).length, built + 1);
  assert.equal(svc.size, 2);
  const m = (await svc.machineOf("d2-c1"))!;
  assert.equal((await m.exec({ cmd: ["jq", "--version"], user: "learner", timeoutMs: 20_000, stdoutLimit: 256, stderrLimit: 256 })).exitCode, 0);
  for (const id of ["d2-c1", "d2-c2"]) await svc.handle({ sessionId: id, action: "STOP", requestedAt: new Date().toISOString() });
});

test("a recipe whose learner script fails is FAILED with the log's tail, and leaves no build container", T, async () => {
  const bad: EnvironmentBundle = { ...bundle, environment: { ...bundle.environment, recipe: { ...recipe, services: [], files: [], learnerScript: "echo about-to-fail; exit 7" } } };
  const svc = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => bad, publish: async (u) => void updates.push(u), log: () => undefined });
  await svc.handle({ sessionId: "d2-bad", action: "START", lessonId: "l", releaseId: "r", contentHash: "h3", minutes: 5, requestedAt: new Date().toISOString() });
  const last = updates.at(-1)!;
  assert.equal(last.status, "FAILED");
  assert.match(last.detail!, /the learner script failed \(exit 7\)\.\nabout-to-fail/);
  const builders = await docker.listContainers({ all: true, filters: { name: ["cinx-lab-build-"] } });
  assert.equal(builders.length, 0, "the build container is removed");
});

test("exploit regression: a learner points nginx's access_log at the supervisor's scripts; nothing is written, the scripts are unchanged, nginx keeps serving as www-data", T, async () => {
  await start("d2-x");
  const sums = "sha256sum /usr/local/lib/lab/handler /usr/local/lib/lab/lib.sh /usr/local/lib/lab/entrypoint /usr/local/lib/lab/svc/nginx/* /etc/lab/services /usr/local/bin/labctl";
  const before = (await sh("d2-x", sums)).stdout;
  assert.match(before, /svc\/nginx\/reload/);
  for (const target of ["/usr/local/lib/lab/svc/nginx/reload", "/usr/local/lib/lab/svc/nginx/start", "/usr/local/lib/lab/handler", "/usr/local/lib/lab/lib.sh", "/etc/nginx/nginx.conf", "/etc/passwd"]) {
    await sh("d2-x", `printf "log_format evil 'echo pwned > /tmp/pwned';\\naccess_log ${target} evil;\\nerror_log ${target};\\n" > /etc/nginx/conf.d/evil.conf`);
    const reload = await sh("d2-x", "labctl reload nginx");
    assert.equal(reload.exitCode, 1, `${target}: ${reload.stdout}`);
    assert.match(reload.stdout, /Permission denied|Read-only|failed/i, `${target}: ${reload.stdout}`);
    assert.match(reload.stdout, /keeps running as it was/);
    const restart = await sh("d2-x", "labctl restart nginx");
    assert.equal(restart.exitCode, 1, `${target}: ${restart.stdout}`);
    await sh("d2-x", "curl -fsS -o /dev/null http://localhost/");
    assert.equal((await sh("d2-x", "curl -fsS -o /dev/null -w '%{http_code}' http://localhost/")).stdout, "200", "nginx still serves the last good configuration");
    assert.equal((await sh("d2-x", sums)).stdout, before, `${target}: the supervisor's files are unchanged`);
  }
  assert.notEqual((await sh("d2-x", "test -e /tmp/pwned")).exitCode, 0);
  // a config nginx accepts (a log in a directory it owns) still works, and the master is www-data throughout
  await sh("d2-x", "printf 'access_log /var/log/nginx/lab.log;\\n' > /etc/nginx/conf.d/evil.conf");
  const ok = await sh("d2-x", "labctl restart nginx");
  assert.equal(ok.exitCode, 0, ok.stdout);
  assert.equal((await sh("d2-x", "ps -o user= -C nginx | sort -u")).stdout, "www-data\n");
  assert.equal((await sh("d2-x", "curl -fsS -o /dev/null -w '%{http_code}' http://localhost:80/")).stdout, "200");

  // no service user and no learner can write the supervisor's files
  const probe = "for f in /usr/local/lib/lab /usr/local/lib/lab/handler /usr/local/lib/lab/lib.sh /usr/local/lib/lab/entrypoint /usr/local/lib/lab/svc /usr/local/lib/lab/svc/nginx /usr/local/lib/lab/svc/nginx/* /etc/lab /etc/lab/services /usr/local/bin/labctl /run/lab; do if [ -w \"$f\" ]; then echo \"WRITABLE $f\"; fi; done; touch /usr/local/lib/lab/new 2>/dev/null && echo CREATED; true";
  for (const user of ["learner", "www-data", "checker"]) assert.equal((await sh("d2-x", probe, user)).stdout, "", `${user} can write nothing of the supervisor's`);
  await stop("d2-x");
});

test("redis and postgresql run as their own users with no capability but the ones they are passed; the supervisor's files are theirs to read, never to write", T, async () => {
  const redisBundle: EnvironmentBundle = { ...bundle, environment: { ...bundle.environment, recipe: { packages: [], services: [{ id: "redis", learnerEditable: true }], files: [], learnerScript: "" } } };
  const svc = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => redisBundle, publish: async (u) => void updates.push(u), log: () => undefined });
  await svc.handle({ sessionId: "d2-r", action: "START", lessonId: "l", releaseId: "r", contentHash: "hr", minutes: 5, requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.status, "READY", JSON.stringify(updates.at(-1)));
  const run = async (service: SessionService, id: string, script: string, user = "learner") => (await (await service.machineOf(id))!.exec({ cmd: ["bash", "-c", script], user, timeoutMs: 60_000, stdoutLimit: 65536, stderrLimit: 4096 }));
  assert.equal((await run(svc, "d2-r", "ps -o user= -C redis-server | sort -u")).stdout, "redis\n");
  assert.equal((await run(svc, "d2-r", "redis-cli ping")).stdout, "PONG\n");
  assert.equal((await run(svc, "d2-r", "labctl status redis")).exitCode, 0);
  // the learner edits the config (their file) and restarts it; redis reads it as the redis user
  assert.equal((await run(svc, "d2-r", "echo 'maxmemory 64mb' >> /etc/redis/redis.conf && labctl restart redis && redis-cli config get maxmemory")).stdout.split("\n").at(-2), "67108864");
  assert.equal((await run(svc, "d2-r", "ps -o user= -C redis-server | sort -u")).stdout, "redis\n");
  assert.equal((await run(svc, "d2-r", "for f in /usr/local/lib/lab/handler /usr/local/lib/lab/svc/redis/start /etc/lab/services; do [ -w $f ] && echo WRITABLE $f; done; true", "redis")).stdout, "");
  await svc.handle({ sessionId: "d2-r", action: "STOP", requestedAt: new Date().toISOString() });

  const pg: EnvironmentBundle = { ...bundle, environment: { imageId: "ubuntu-postgres", profile: "STANDARD", recipe: null, setupScript: "", workDir: "/home/learner/lab", previewPort: null } };
  const pgs = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => pg, publish: async (u) => void updates.push(u), log: () => undefined });
  await pgs.handle({ sessionId: "d2-p", action: "START", lessonId: "l", releaseId: "r", contentHash: "hp", minutes: 5, requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.status, "READY", JSON.stringify(updates.at(-1)));
  assert.equal((await run(pgs, "d2-p", "ps -o user= -C postgres | sort -u")).stdout, "postgres\n");
  assert.equal((await run(pgs, "d2-p", "labctl reload postgresql; echo rc=$?")).stdout.trim().split("\n").at(-1), "rc=0");
  assert.equal((await run(pgs, "d2-p", "psql -tAc 'select 1+1'")).stdout, "2\n");
  assert.equal((await run(pgs, "d2-p", "for f in /usr/local/lib/lab/handler /usr/local/lib/lab/svc/postgresql/start /etc/lab/services; do [ -w $f ] && echo WRITABLE $f; done; true", "postgres")).stdout, "");
  await pgs.handle({ sessionId: "d2-p", action: "STOP", requestedAt: new Date().toISOString() });
});

test("ROOT is refused on runc without RUNNER_ALLOW_ROOT_ON_RUNC, and with it the learner has sudo (written at start, with a recipe's service too)", T, async () => {
  const rootBundle: EnvironmentBundle = { ...bundle, environment: { imageId: "ubuntu-base", profile: "ROOT", recipe: null, setupScript: "echo rooted > /tmp/rooted", workDir: "/home/learner/lab", previewPort: null } };
  const refused = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => rootBundle, publish: async (u) => void updates.push(u), log: () => undefined });
  await refused.handle({ sessionId: "d2-root0", action: "START", lessonId: "l", releaseId: "r", contentHash: "h4", minutes: 5, requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.status, "FAILED");
  assert.match(updates.at(-1)!.detail!, /needs the runsc runtime/);
  assert.equal((await lab.list()).filter((c) => c.labels[LABELS.session] === "d2-root0").length, 0);

  const allowed = { ...config, lab: { ...config.lab, allowRootOnRunc: true } };
  const svc = new SessionService({ lab, catalog: envCatalog, config: allowed, bundle: async () => rootBundle, publish: async () => undefined, log: (m) => logs.push(m) });
  await svc.handle({ sessionId: "d2-root1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h4", minutes: 5, requestedAt: new Date().toISOString() });
  const run = async (id: string, script: string, user = "learner") => (await (await svc.machineOf(id))!.exec({ cmd: ["bash", "-c", script], user, timeoutMs: 60_000, stdoutLimit: 65536, stderrLimit: 4096 }));
  assert.equal((await run("d2-root1", "sudo -n id -u && cat /tmp/rooted")).stdout, "0\nrooted\n");
  assert.ok(logs.some((l) => /RUNNER_ALLOW_ROOT_ON_RUNC=true/.test(l)), "the warning is logged");
  await svc.handle({ sessionId: "d2-root1", action: "STOP", requestedAt: new Date().toISOString() });

  const withRecipe: EnvironmentBundle = { ...rootBundle, environment: { ...rootBundle.environment, recipe: { ...recipe, learnerScript: "" } } };
  const svc2 = new SessionService({ lab, catalog: envCatalog, config: allowed, bundle: async () => withRecipe, publish: async () => undefined, log: () => undefined });
  await svc2.handle({ sessionId: "d2-root2", action: "START", lessonId: "l", releaseId: "r", contentHash: "h5", minutes: 5, requestedAt: new Date().toISOString() });
  const m2 = (await svc2.machineOf("d2-root2"))!;
  const out = await m2.exec({ cmd: ["bash", "-c", "sudo -n id -u; labctl status nginx; ls /etc/sudoers.d"], user: "learner", timeoutMs: 60_000, stdoutLimit: 4096, stderrLimit: 1024 });
  assert.match(out.stdout, /^0\nnginx: running/);
  await svc2.handle({ sessionId: "d2-root2", action: "STOP", requestedAt: new Date().toISOString() });
});

test("a STANDARD machine from the image's own daemon: ubuntu-postgres has PostgreSQL started by the supervisor, learner without sudo", T, async () => {
  const pg: EnvironmentBundle = { ...bundle, environment: { imageId: "ubuntu-postgres", profile: "STANDARD", recipe: null, setupScript: "", workDir: "/home/learner/lab", previewPort: null } };
  const svc = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => pg, publish: async (u) => void updates.push(u), log: () => undefined });
  await svc.handle({ sessionId: "d2-pg", action: "START", lessonId: "l", releaseId: "r", contentHash: "h6", minutes: 5, requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.status, "READY", JSON.stringify(updates.at(-1)));
  const m = (await svc.machineOf("d2-pg"))!;
  const out = await m.exec({ cmd: ["bash", "-c", "psql -tAc 'select 6*7'; sudo -n true; echo sudo=$?; labctl status postgresql"], user: "learner", timeoutMs: 60_000, stdoutLimit: 4096, stderrLimit: 1024 });
  assert.match(out.stdout, /^42\nsudo=1\npostgresql: running/);
  await svc.handle({ sessionId: "d2-pg", action: "STOP", requestedAt: new Date().toISOString() });
});

/** Starts a machine of the given recipe on the image, runs `body` with a shell into it, and stops it. */
async function withMachine(id: string, recipe: unknown, body: (run: (script: string, user?: string) => Promise<{ stdout: string; exitCode: number | null }>) => Promise<void>, imageId = "ubuntu-node") {
  const b: EnvironmentBundle = { ...bundle, environment: { imageId, profile: "STANDARD", recipe, setupScript: "", workDir: "/home/learner/lab", previewPort: null } };
  const svc = new SessionService({ lab, catalog: envCatalog, config, bundle: async () => b, publish: async (u) => void updates.push(u), log: () => undefined });
  await svc.handle({ sessionId: id, action: "START", lessonId: "l", releaseId: "r", contentHash: `h-${id}`, minutes: 5, requestedAt: new Date().toISOString() });
  assert.equal(updates.at(-1)!.status, "READY", JSON.stringify(updates.at(-1)));
  const run = async (script: string, user = "learner") => (await (await svc.machineOf(id))!.exec({ cmd: ["bash", "-c", script], user, timeoutMs: 120_000, stdoutLimit: 65536, stderrLimit: 4096 }));
  try {
    await body(run);
  } finally {
    await svc.handle({ sessionId: id, action: "STOP", requestedAt: new Date().toISOString() });
  }
}

test("the lab's own app runs as learner (uid 1000, no capability) at boot; labctl restart app restarts it; its port answers", T, async () => {
  const server = "require('http').createServer((q,s)=>s.end('app '+process.getuid())).listen(3000)";
  await withMachine("d2-app", { packages: [], services: [], files: [{ path: "app/server.js", content: server, executable: false }], learnerScript: "", app: { command: "node server.js", dir: "app", port: 3000 } }, async (run) => {
    await run("for i in $(seq 1 150); do curl -fsS localhost:3000 >/dev/null 2>&1 && break; sleep 0.2; done");
    assert.equal((await run("curl -fsS localhost:3000")).stdout, "app 1000", (await run("cat /tmp/lab-app.log; ps -eo user:20=,args=", "root")).stdout);
    const pid = (await run("pgrep -f 'node server.js' | head -n 1")).stdout.trim();
    assert.equal((await run(`stat -c %u /proc/${pid}`)).stdout.trim(), "1000");
    assert.equal((await run(`grep CapEff /proc/${pid}/status | awk '{print $2}'`)).stdout.trim(), "0000000000000000");
    assert.equal((await run("labctl restart app; echo rc=$?")).stdout.trim().split("\n").at(-1), "rc=0");
    await run("for i in $(seq 1 150); do curl -fsS localhost:3000 >/dev/null 2>&1 && break; sleep 0.2; done");
    assert.notEqual((await run("pgrep -f 'node server.js' | head -n 1")).stdout.trim(), pid, "a new process after the restart");
    assert.equal((await run("labctl status app")).exitCode, 0);
  });
});

test("boot and learnerRestarts: a service off boot waits for labctl restart; one the learner may not restart is status only", T, async () => {
  await withMachine("d2-flags", { packages: [], services: [{ id: "redis", learnerEditable: false, boot: false }, { id: "nginx", learnerEditable: false, learnerRestarts: false }], files: [], learnerScript: "" }, async (run) => {
    assert.notEqual((await run("redis-cli ping")).stdout, "PONG\n", "redis waits for the learner");
    assert.equal((await run("labctl restart redis >/dev/null; redis-cli ping")).stdout, "PONG\n");
    const refused = await run("labctl restart nginx");
    assert.equal(refused.exitCode, 2);
    assert.match(refused.stdout, /keeps nginx as it is/);
    assert.equal((await run("labctl status nginx")).exitCode, 0);
  }, "ubuntu-base");
});

for (const [id, user, probe, expect] of [
  ["apache2", "www-data", "curl -fsS -o /dev/null -w '%{http_code}' localhost:80", "200"],
  ["mariadb", "mysql", "mariadb -NBe 'select 1+1'", "2"],
  ["memcached", "memcache", "printf 'stats\\r\\nquit\\r\\n' | nc -q1 127.0.0.1 11211 | grep -c 'STAT pid'", "1"],
  ["mosquitto", "mosquitto", "for i in $(seq 1 25); do (exec 3<>/dev/tcp/127.0.0.1/1883) 2>/dev/null && echo open && break; sleep 0.2; done", "open"],
  ["rabbitmq", "rabbitmq", "for i in $(seq 1 75); do (exec 3<>/dev/tcp/127.0.0.1/5672) 2>/dev/null && echo open && break; sleep 0.4; done", "open"],
] as const) {
  test(`${id} runs as ${user} with no root process of its own, answers on its port, and labctl status sees it`, T, async () => {
    await withMachine(`d2-${id}`, { packages: id === "memcached" ? ["netcat-openbsd"] : [], services: [{ id, learnerEditable: true }], files: [], learnerScript: "" }, async (run) => {
      assert.equal((await run(probe)).stdout.trim().split("\n").at(-1), expect, `${id} answers`);
      const users = (await run(`ps -eo user:32=,comm= | awk '$1 != "root" && $1 != "learner" {print $1}' | sort -u`)).stdout.trim().split("\n");
      assert.ok(users.includes(user), `${id} has processes as ${user}: ${users}`);
      // root keeps only the container's init, the supervisor (bash, sleep) and its labctl socket (socat)
      const rootOnes = (await run(`ps -eo user:32=,args= | awk '$1 == "root"' | grep -v -e docker-init -e 'sleep infinity' -e socat -e 'lab/entrypoint' -e 'ps -eo' -e awk -e grep || true`)).stdout.trim();
      assert.equal(rootOnes, "", "no service process runs as root");
      assert.equal((await run(`labctl status ${id}`)).exitCode, 0);
    }, "ubuntu-base");
  });
}
