import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { parseEnvironments } from "../src/envcatalog.ts";
import { runEnvironmentJob } from "../src/envcheck.ts";
import { machineCreateOptions, MACHINE_CAPS } from "../src/labdocker.ts";
import { LABELS, RECIPE_REPO } from "../src/labmachine.ts";
import { ALL_SCRIPTS, HANDLER_SCRIPT, LABCTL_SCRIPT } from "../src/labscripts.ts";
import { buildArchives, capabilityUnion, MachineSetupError, normalizeRecipe, planMachine, RecipeBuildError, RecipeImages, recipeKey } from "../src/recipe.ts";
import { SessionService, SUDOERS_RULE } from "../src/session.ts";
import type { EnvironmentBundle } from "../src/types.ts";
import { envBundle, envCatalog, envJob, FakeLab, flush, labConfig, recorder, scriptOf } from "./lab-fixtures.ts";
import { readTar } from "./tar-reader.ts";

const nginxRecipe = { packages: [], services: [{ id: "nginx", learnerEditable: true }], files: [{ path: "index.html", content: "hello recipe\n", executable: false }], learnerScript: "" };
const std = (over: Partial<EnvironmentBundle["environment"]> = {}): EnvironmentBundle => ({ ...envBundle, environment: { imageId: "ubuntu-base", profile: "STANDARD", recipe: nginxRecipe, setupScript: "", workDir: "/home/learner/lab", previewPort: 80, ...over } });
const root = (over: Partial<EnvironmentBundle["environment"]> = {}): EnvironmentBundle => ({ ...envBundle, environment: { ...envBundle.environment, profile: "ROOT", ...over } });
const refuses = (fn: () => unknown, re: RegExp) => assert.throws(fn, (e: Error) => e instanceof MachineSetupError && re.test(e.message), String(re));
const config = (over: Partial<typeof labConfig.lab> = {}, runtime = "runc") => ({ ...labConfig, docker: { ...labConfig.docker, containerRuntime: runtime }, lab: { ...labConfig.lab, ...over } });

test("the catalog's recipe and profiles load: services with their capabilities, who runs checks and solves", () => {
  const nginx = envCatalog.recipe.services.get("nginx")!;
  assert.deepEqual(nginx.packages, ["nginx"]);
  assert.equal(nginx.test, "nginx -t");
  assert.ok(nginx.editable.includes("/etc/nginx/sites-available"));
  assert.deepEqual(envCatalog.profiles.STANDARD, { learnerSudo: false, setupScript: false, checkUser: "checker", solveUser: "learner" });
  assert.equal(envCatalog.profiles.ROOT.checkUser, "root");
  assert.equal(envCatalog.profiles.ROOT.runtime, "runsc");
  assert.equal(envCatalog.recipe.maxPackages, 30);
});

test("a catalog service that asks for a capability the supervisor may not hold stops the runner", () => {
  const text = (path: string) => path;
  void text;
  const yaml = (caps: string) => `
schemaVersion: "1.1"
profiles: { STANDARD: { checkUser: checker, solveUser: learner }, ROOT: { checkUser: root, solveUser: root, runtime: runsc } }
recipe:
  maxPackages: 1
  maxFiles: 1
  maxFileBytes: 1
  maxLearnerScriptBytes: 1
  packages: [curl]
  services:
    - { id: nginx, user: www-data, dirs: [/var/log/nginx], packages: [], start: s, reload: r, stop: t, test: "true", editable: [/etc/x], ports: [1], capabilities: [${caps}] }
machine: { cpus: 1, memoryMb: 1, diskMb: 1, pidsLimit: 1, user: learner, workDir: /home/learner/lab, maxTerminals: 3, archiveMaxMb: 50 }
session: { defaultMinutes: 1, maxMinutes: 1, idleMinutes: 1, authorIdleMinutes: 1 }
scripts: { setupTimeoutSec: 1, checkTimeoutSec: 1, solveTimeoutSec: 1, messageChars: 1 }
egress: [a.example]
images: [{ id: i, image: "i:1" }]
`;
  assert.ok(parseEnvironments(yaml("SETUID")).recipe.services.has("nginx"));
  assert.throws(() => parseEnvironments(yaml("SYS_ADMIN")), /capability SYS_ADMIN/);
  assert.throws(() => parseEnvironments(yaml("NET_RAW")), /capability NET_RAW/);
  assert.throws(() => parseEnvironments(yaml("SETUID").replace("user: www-data", "user: root")), /user "root" is missing or root/);
  assert.throws(() => parseEnvironments(yaml("SETUID").replace("user: www-data, ", "")), /user "" is missing or root/);
  assert.throws(() => parseEnvironments(yaml("SETUID").replace("id: nginx", "id: app")), /the lab's own program's/);
  assert.throws(() => parseEnvironments(yaml("SETUID").replace("dirs: [/var/log/nginx]", "dirs: [var/log]")), /not absolute and clean/);
});

test("a recipe is checked against the catalog again: packages, services, images, paths, sizes", () => {
  const ok = normalizeRecipe(envCatalog, "ubuntu-base", { ...nginxRecipe, packages: ["curl", "curl", "jq"] });
  assert.deepEqual(ok.packages, ["curl", "jq"], "duplicates collapse");
  assert.deepEqual(ok.services, [{ id: "nginx", learnerEditable: true, boot: true, learnerRestarts: true }]);
  assert.deepEqual(normalizeRecipe(envCatalog, "ubuntu-base", { services: [{ id: "nginx", boot: false, learnerRestarts: false }] }).services,
    [{ id: "nginx", learnerEditable: true, boot: false, learnerRestarts: false }]);
  assert.equal(ok.app, null);
  assert.deepEqual(normalizeRecipe(envCatalog, "ubuntu-base", { app: { command: " node server.js ", dir: "app/", port: 3000 } }).app, { command: "node server.js", dir: "app", port: 3000 });
  assert.deepEqual(normalizeRecipe(envCatalog, "ubuntu-base", null).files, []);
  const bad = (raw: object, re: RegExp, image = "ubuntu-base") => refuses(() => normalizeRecipe(envCatalog, image, raw), re);
  bad({ packages: ["openssh-server"] }, /packages: openssh-server is not offered/);
  bad({ packages: ["curl; rm -rf /"] }, /not a package name/);
  bad({ packages: Array.from({ length: 31 }, (_, i) => `p${i}`) }, /not offered|at most/);
  bad({ services: [{ id: "mysql" }] }, /mysql is not offered/);
  bad({ services: [{ id: "postgresql" }] }, /postgresql is not offered on ubuntu-base/);
  bad({ services: [{ id: "nginx" }, { id: "nginx" }] }, /listed twice/);
  bad({ files: [{ path: "../x", content: "" }] }, /clean relative path/);
  bad({ files: [{ path: "/etc/passwd", content: "" }] }, /clean relative path/);
  bad({ files: [{ path: "a//b", content: "" }] }, /clean relative path/);
  bad({ files: [{ path: "a", content: "" }, { path: "a", content: "" }] }, /listed twice/);
  bad({ files: [{ path: "a", content: "" }, { path: "a/b", content: "" }] }, /file and also a directory/);
  bad({ files: [{ path: "big", content: "x".repeat(262145) }] }, /over 262144 bytes/);
  bad({ files: Array.from({ length: 51 }, (_, i) => ({ path: `f${i}`, content: "" })) }, /at most 50/);
  bad({ learnerScript: "x".repeat(32769) }, /learnerScript/);
  bad({ app: { command: " " } }, /app: needs a command/);
  bad({ app: { command: "a\nb" } }, /app.command: is one line/);
  bad({ app: { command: "x".repeat(501) } }, /app.command: over 500/);
  bad({ app: { command: "node s.js", dir: "../etc" } }, /app.dir/);
  bad({ app: { command: "node s.js", dir: "a'b" } }, /app.dir/);
  bad({ app: { command: "node s.js", port: 70000 } }, /app.port/);
  assert.ok(normalizeRecipe(envCatalog, "ubuntu-postgres", { services: [{ id: "postgresql" }] }).services.length === 1);
});

test("capability union: the services' capabilities, each once, in a fixed order; none for no services", () => {
  assert.deepEqual(capabilityUnion(envCatalog, []), []);
  assert.deepEqual(capabilityUnion(envCatalog, [], true), ["SETGID", "SETUID"], "an app alone still needs the supervisor to drop to learner");
  assert.deepEqual(capabilityUnion(envCatalog, [{ id: "redis" }]), ["SETGID", "SETUID"]);
  assert.deepEqual(capabilityUnion(envCatalog, [{ id: "nginx" }, { id: "redis" }]), ["SETGID", "SETUID", "NET_BIND_SERVICE"]);
  for (const id of envCatalog.recipe.services.keys()) {
    const caps = capabilityUnion(envCatalog, [{ id }]);
    assert.ok(!caps.some((c) => ["CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID"].includes(c)), `${id}: ${caps}`);
    const def = envCatalog.recipe.services.get(id)!;
    assert.ok(def.user && def.user !== "root", `${id} runs as its own user`);
  }
  assert.deepEqual(capabilityUnion(envCatalog, [{ id: "redis" }, { id: "nginx" }]), capabilityUnion(envCatalog, [{ id: "nginx" }, { id: "redis" }]));
});

test("profile options: STANDARD is the default, keeps only its services' capabilities, never gains privileges; ROOT keeps the sudo set", () => {
  const cfg = config({}, "runc");
  const plan = planMachine(std({ profile: undefined }), envCatalog, cfg);
  assert.equal(plan.profile, "STANDARD");
  assert.deepEqual(plan.caps, ["SETGID", "SETUID", "NET_BIND_SERVICE"]);
  assert.equal(plan.noNewPrivileges, true);
  assert.equal(plan.useRecipeImage, true);
  const bare = planMachine(std({ recipe: null }), envCatalog, cfg);
  assert.deepEqual(bare.caps, [], "no services: no capability at all");
  assert.equal(bare.useRecipeImage, true, "even an empty STANDARD machine runs from a recipe image (no sudo, the supervisor, checker)");
  const pg = planMachine(std({ imageId: "ubuntu-postgres", recipe: null }), envCatalog, cfg);
  assert.deepEqual(pg.services, [{ id: "postgresql", learnerEditable: false, boot: true, learnerRestarts: true }], "the image's own daemon is the supervisor's");
  assert.deepEqual(pg.caps, ["SETGID", "SETUID"], "PostgreSQL runs as postgres: the supervisor needs no file-ownership capability");
  const r = planMachine(root(), envCatalog, cfg);
  assert.equal(r.profile, "ROOT");
  assert.deepEqual(r.caps, MACHINE_CAPS);
  assert.equal(r.noNewPrivileges, false);
  assert.equal(r.useRecipeImage, false, "ROOT without a recipe runs the base image as it is");
  assert.equal(planMachine(root({ recipe: nginxRecipe }), envCatalog, cfg).useRecipeImage, true);
});

test("refusals: a setup script on STANDARD, a bad recipe, an unknown profile or image, ROOT on runc without the flag", () => {
  refuses(() => planMachine(std({ setupScript: "apt-get install x" }), envCatalog, config()), /no setup script/);
  refuses(() => planMachine(std({ recipe: { packages: ["nmap"] } }), envCatalog, config()), /nmap is not offered/);
  refuses(() => planMachine(std({ profile: "ADMIN" as never }), envCatalog, config()), /unknown machine profile/);
  refuses(() => planMachine(std({ imageId: "nope" }), envCatalog, config()), /no image nope/);
  refuses(() => planMachine(root(), envCatalog, config({ allowRootOnRunc: false }, "runc")), /needs the runsc runtime.*RUNNER_ALLOW_ROOT_ON_RUNC/);
  const allowed = planMachine(root(), envCatalog, config({ allowRootOnRunc: true }, "runc"));
  assert.match(allowed.warning!, /development only/);
  assert.equal(planMachine(root(), envCatalog, config({ allowRootOnRunc: false }, "runsc")).warning, null);
  assert.equal(planMachine(std(), envCatalog, config({ allowRootOnRunc: false }, "runc")).profile, "STANDARD", "STANDARD runs on either runtime");
});

test("Docker options of a STANDARD machine: the union only, no-new-privileges, and a build container that only sleeps", () => {
  const spec = { image: "i", name: "n", hostname: "h", workDir: "/home/learner/lab", containerRuntime: "runc", cpus: 1, memoryMb: 1024, diskMb: 2048, pidsLimit: 512, labels: {}, env: [] };
  const o = machineCreateOptions({ ...spec, caps: ["NET_BIND_SERVICE"], noNewPrivileges: true }, "net", false);
  assert.deepEqual(o.HostConfig!.CapDrop, ["ALL"]);
  assert.deepEqual(o.HostConfig!.CapAdd, ["NET_BIND_SERVICE"]);
  assert.deepEqual(o.HostConfig!.SecurityOpt, ["no-new-privileges"]);
  assert.equal(o.Entrypoint, undefined);
  const b = machineCreateOptions({ ...spec, entrypoint: ["sleep", "infinity"] }, "net", false);
  assert.deepEqual(b.Entrypoint, ["sleep", "infinity"]);
  assert.deepEqual(b.HostConfig!.CapAdd, MACHINE_CAPS, "the default stays the ROOT set");
  assert.equal(b.HostConfig!.SecurityOpt, undefined);
});

test("the supervisor's scripts are valid bash", () => {
  for (const [name, script] of Object.entries(ALL_SCRIPTS)) {
    const res = spawnSync("bash", ["-n"], { input: script, encoding: "utf8" });
    assert.equal(res.status, 0, `${name}: ${res.stderr}`);
  }
});

const handler = (line: string) => spawnSync("bash", ["-c", HANDLER_SCRIPT], { input: line, encoding: "utf8", timeout: 10_000 });

test("labctl verb parsing, supervisor side: only reload, restart and status of a catalog service id; anything else is refused with 2", () => {
  for (const line of ["shutdown nginx\n", "reload nginx extra\n", "reload ../etc\n", "reload NGINX\n", "reload nginx;id\n", "reload $(id)\n", "reload\n", "\n", "exec /bin/sh\n", "reload nginx\r\n", "RELOAD nginx\n"]) {
    const res = handler(line);
    assert.equal(res.stdout.split("\n")[0], "2", `${JSON.stringify(line)}: ${res.stdout}`);
    assert.match(res.stdout, /labctl: (refused|no service|no request)/);
  }
  // a well-formed request for a service this machine does not run (no /etc/lab/services here) is refused too
  assert.match(handler("restart redis\n").stdout, /^2\nlabctl: no service redis/);
});

function labctl(args: string[]) {
  const dir = mkdtempSync(join(tmpdir(), "labctl-"));
  const file = join(dir, "labctl");
  writeFileSync(file, LABCTL_SCRIPT);
  return spawnSync("bash", [file, ...args], { encoding: "utf8", timeout: 10_000 });
}

test("labctl verb parsing, learner side: usage for a wrong verb, name or count; a machine with no supervisor says so", () => {
  for (const args of [[], ["reload"], ["reload", "nginx", "x"], ["stop", "nginx"], ["reload", "../x"], ["reload", "Nginx"], ["reload", "n;id"], ["", ""]]) {
    const res = labctl(args);
    assert.equal(res.status, 2, JSON.stringify(args));
    assert.match(res.stderr, /usage: labctl reload\|restart\|status <service>/);
  }
  const none = labctl(["reload", "nginx"]);
  assert.equal(none.status, 1);
  assert.match(none.stderr, /runs no services/);
});

test("the recipe image is keyed by the base image, the work dir, the recipe and the services' definitions", () => {
  const plan = planMachine(std(), envCatalog, config());
  const key = recipeKey(envCatalog, plan, "sha256:a", "/home/learner/lab");
  assert.match(key, /^[0-9a-f]{24}$/);
  assert.equal(recipeKey(envCatalog, planMachine(std(), envCatalog, config()), "sha256:a", "/home/learner/lab"), key);
  assert.notEqual(recipeKey(envCatalog, plan, "sha256:b", "/home/learner/lab"), key, "a rebuilt base image rebuilds");
  assert.notEqual(recipeKey(envCatalog, plan, "sha256:a", "/home/learner/other"), key);
  assert.notEqual(recipeKey(envCatalog, planMachine(std({ recipe: { ...nginxRecipe, packages: ["jq"] } }), envCatalog, config()), "sha256:a", "/home/learner/lab"), key);
  assert.notEqual(recipeKey(envCatalog, planMachine(std({ recipe: { ...nginxRecipe, learnerScript: "git clone x" } }), envCatalog, config()), "sha256:a", "/home/learner/lab"), key);
  assert.notEqual(recipeKey(envCatalog, planMachine(std({ recipe: { ...nginxRecipe, services: [{ id: "nginx", learnerEditable: false }] } }), envCatalog, config()), "sha256:a", "/home/learner/lab"), key);
});

test("the build's inputs: packages, services, editable paths and the supervisor as root; the recipe's files and directories as the learner", () => {
  const plan = planMachine(std({ recipe: { ...nginxRecipe, packages: ["jq"], files: [{ path: "app/server.js", content: "x", executable: true }, { path: "index.html", content: "hi", executable: false }] } }), envCatalog, config());
  const { inputs, files } = buildArchives(envCatalog, plan, "/home/learner/lab");
  const inp = new Map(readTar(inputs).map((f) => [f.path, f]));
  assert.equal(inp.get("lab-build/packages")!.content, "jq\nnginx\n");
  assert.equal(inp.get("lab-build/services")!.content, "nginx\n");
  assert.match(inp.get("lab-build/editable")!.content, /^\/etc\/nginx\/sites-available\n/);
  assert.equal(inp.get("lab-build/assets/svc/nginx/test")!.content, "#!/bin/bash\nnginx -t\n");
  assert.equal(inp.get("lab-build/assets/svc/nginx/ports")!.content, "80\n443\n");
  assert.equal(inp.get("lab-build/assets/entrypoint")!.mode, 0o755);
  assert.equal(inp.get("lab-build/assets/svc/nginx/user")!.content, "www-data\n");
  assert.equal(inp.get("lab-build/assets/svc/nginx/ambient")!.content, "+net_bind_service", "only the service's own capability is passed on");
  assert.match(inp.get("lab-build/owned")!.content, /^www-data d \/var\/log\/nginx\nwww-data d \/var\/lib\/nginx\nwww-data f \/run\/nginx.pid\n$/);
  assert.ok(inp.has("lab-build/assets/lib.sh"));
  assert.ok([...inp.values()].every((f) => f.uid === 0 && f.gid === 0), "inputs are root's");
  const own = readTar(files);
  assert.deepEqual(own.filter((f) => f.dir).map((f) => f.path), ["home/learner/lab", "home/learner/lab/app"]);
  assert.ok(own.every((f) => f.uid === 1000 && f.gid === 1000));
  assert.equal(own.find((f) => f.path === "home/learner/lab/app/server.js")!.mode, 0o755);
  assert.equal(own.find((f) => f.path === "home/learner/lab/index.html")!.content, "hi");
  const noEditable = buildArchives(envCatalog, planMachine(std({ recipe: { ...nginxRecipe, services: [{ id: "nginx", learnerEditable: false }] } }), envCatalog, config()), "/home/learner/lab");
  assert.equal(readTar(noEditable.inputs).find((f) => f.path === "lab-build/editable")!.content, "", "learnerEditable false: nothing is handed to the learner");
  assert.equal(inp.get("lab-build/boot")!.content, "nginx\n");
  assert.equal(inp.get("lab-build/restartable")!.content, "nginx\n");
});

test("boot and learnerRestarts per service: a service left off boot waits for labctl; one the learner may not restart is status only", () => {
  const plan = planMachine(std({ recipe: { ...nginxRecipe, services: [{ id: "nginx", boot: false, learnerRestarts: false }] } }), envCatalog, config());
  const inp = new Map(readTar(buildArchives(envCatalog, plan, "/home/learner/lab").inputs).map((f) => [f.path, f]));
  assert.equal(inp.get("lab-build/services")!.content, "nginx\n");
  assert.equal(inp.get("lab-build/boot")!.content, "");
  assert.equal(inp.get("lab-build/restartable")!.content, "");
});

test("the lab's own app: a service run as learner with no capability, its command in a file of its own, started in its dir and on the boot list", () => {
  const plan = planMachine(std({ recipe: { ...nginxRecipe, app: { command: "node server.js --port 3000 $(whoami)", dir: "app", port: 3000 } } }), envCatalog, config());
  const inp = new Map(readTar(buildArchives(envCatalog, plan, "/home/learner/lab").inputs).map((f) => [f.path, f]));
  assert.equal(inp.get("lab-build/services")!.content, "nginx\napp\n");
  assert.equal(inp.get("lab-build/boot")!.content, "nginx\napp\n");
  assert.equal(inp.get("lab-build/restartable")!.content, "nginx\napp\n");
  assert.equal(inp.get("lab-build/assets/svc/app/user")!.content, "learner\n");
  assert.equal(inp.get("lab-build/assets/svc/app/ambient")!.content, "", "the app keeps no capability");
  assert.equal(inp.get("lab-build/assets/svc/app/command")!.content, "node server.js --port 3000 $(whoami)\n");
  assert.equal(inp.get("lab-build/assets/svc/app/ports")!.content, "3000\n");
  const start = inp.get("lab-build/assets/svc/app/start")!.content!;
  assert.match(start, /cd '\/home\/learner\/lab\/app'/);
  assert.ok(!start.includes("node server.js"), "the command is never pasted into the script");
  assert.match(inp.get("lab-build/assets/svc/app/stop")!.content!, /kill -TERM -- "-\$\(cat \/tmp\/lab-app.pid\)"/);
  assert.notEqual(recipeKey(envCatalog, plan, "sha256:a", "/home/learner/lab"),
    recipeKey(envCatalog, planMachine(std({ recipe: { ...nginxRecipe, app: { command: "node other.js", dir: "app", port: 3000 } } }), envCatalog, config()), "sha256:a", "/home/learner/lab"));
});

function images(handler?: ConstructorParameters<typeof FakeLab>[0], over: Partial<typeof labConfig.lab> = {}) {
  const lab = new FakeLab(handler);
  const logs: string[] = [];
  const recipes = new RecipeImages(lab, envCatalog, config(over), (m) => logs.push(m), () => Date.parse("2026-11-15T10:00:00Z"));
  return { lab, recipes, logs };
}

test("a recipe image is built once per key: concurrent starts wait for one build, a later start reuses it and marks it used", async () => {
  const { lab, recipes } = images();
  const plan = planMachine(std(), envCatalog, config());
  let builds = 0;
  const [a, b, c] = await Promise.all([1, 2, 3].map(() => recipes.ensure(plan, "/home/learner/lab", () => builds++)));
  assert.equal(a, b);
  assert.equal(b, c);
  assert.match(a, new RegExp(`^${RECIPE_REPO}:[0-9a-f]{24}$`));
  assert.equal(lab.machines.length, 1, "one build container");
  assert.equal(lab.commits.length, 1);
  assert.equal(builds, 3, "every caller is told a build is needed (the PULLING stage)");
  assert.ok(lab.machines[0].removed);
  const spec = lab.specs[0];
  assert.match(spec.name, /^cinx-lab-build-/);
  assert.deepEqual(spec.entrypoint, ["sleep", "infinity"]);
  assert.equal(spec.noNewPrivileges, true);
  assert.ok(!spec.caps!.includes("NET_BIND_SERVICE") && spec.caps!.includes("SETUID"), "apt's capabilities, not a service's");
  assert.deepEqual(lab.commits[0].changes.slice(0, 2), ['ENTRYPOINT ["/usr/local/lib/lab/entrypoint"]', "CMD []"]);
  const script = lab.machines[0].execs.map(scriptOf);
  assert.ok(script[0]!.startsWith("set -euo pipefail"), "the trusted prepare script runs first, as root");
  assert.equal(lab.machines[0].execs[0].user, "root");
  assert.equal(lab.used.get(a), Math.floor(Date.parse("2026-11-15T10:00:00Z") / 86_400_000));
  let again = 0;
  assert.equal(await recipes.ensure(plan, "/home/learner/lab", () => again++), a);
  assert.equal(again, 0, "no build the second time");
  assert.equal(lab.machines.length, 1);
});

test("the learner script runs as learner in the work dir after the files, and a recipe without one has no such step", async () => {
  const { lab, recipes } = images();
  await recipes.ensure(planMachine(std({ recipe: { ...nginxRecipe, learnerScript: "git clone https://github.com/x/y app" } }), envCatalog, config()), "/home/learner/lab");
  const execs = lab.machines[0].execs;
  assert.equal(execs.length, 3);
  assert.deepEqual([execs[1].user, execs[1].cwd, scriptOf(execs[1])], ["learner", "/home/learner/lab", "git clone https://github.com/x/y app"]);
  assert.equal(execs[2].user, "root");
  assert.deepEqual(lab.machines[0].archives.map((a) => a.dir), ["/tmp", "/"]);
  const other = images();
  await other.recipes.ensure(planMachine(std(), envCatalog, config()), "/home/learner/lab");
  assert.equal(other.lab.machines[0].execs.length, 2);
});

test("a failed build is a MachineSetupError with the log's tail, commits nothing, removes the container, and the next start tries again", async () => {
  let fail = true;
  const { lab, recipes } = images((req) => (fail && scriptOf(req)?.startsWith("set -euo pipefail") ? { exitCode: 100, stdout: "E: Unable to locate package nginx\n" } : undefined));
  const plan = planMachine(std(), envCatalog, config());
  await assert.rejects(recipes.ensure(plan, "/home/learner/lab"), (e: Error) => e instanceof RecipeBuildError && e instanceof MachineSetupError && /installing packages and the supervisor failed \(exit 100\)\.\nE: Unable to locate package nginx/.test(e.message));
  assert.equal(lab.commits.length, 0);
  assert.ok(lab.machines[0].removed);
  fail = false;
  await recipes.ensure(plan, "/home/learner/lab");
  assert.equal(lab.commits.length, 1, "a failure is not remembered");
  const slow = images((req) => (scriptOf(req)?.startsWith("set -euo") ? { exitCode: 124, timedOut: true } : undefined));
  await assert.rejects(slow.recipes.ensure(plan, "/home/learner/lab"), /timed out/);
  const noBase = new FakeLab();
  noBase.images.clear();
  await assert.rejects(new RecipeImages(noBase, envCatalog, config(), () => undefined).ensure(plan, "/home/learner/lab"), /run images\/build.sh env/);
});

test("GC removes recipe images unused for the configured days and used by no container, and nothing else", async () => {
  const { lab, recipes } = images(undefined, { recipeImageGcDays: 14 });
  const now = Date.parse("2026-11-15T10:00:00Z");
  const day = 86_400_000;
  const img = (id: string, ageDays: number, inUse = false) => ({ id, ref: `${RECIPE_REPO}:${id}`, createdMs: now - 99 * day, lastUsedMs: now - ageDays * day, inUse });
  lab.recipeImages = [img("old", 20), img("edge", 13), img("busy", 90, true), img("fresh", 0), img("older", 15)];
  assert.equal(await recipes.gc(), 2);
  assert.deepEqual(lab.removedImages.sort(), ["old", "older"]);
});

test("a STANDARD session: PULLING while the image builds, then BOOTING, SETUP, READY; no root step, no sudo rule, no chown; the machine is the recipe's image", async () => {
  const lab = new FakeLab();
  const rec = recorder();
  const logs: string[] = [];
  const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => std(), publish: rec.publish, log: (m) => logs.push(m) });
  await service.handle({ sessionId: "s1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", purpose: "LEARN", minutes: 30, requestedAt: new Date().toISOString() });
  assert.deepEqual(rec.statuses(), ["STARTING:PULLING", "STARTING:BOOTING", "STARTING:SETUP", "READY"]);
  const machine = lab.machines.at(-1)!;
  const spec = lab.specs.at(-1)!;
  assert.match(spec.image, new RegExp(`^${RECIPE_REPO}:`));
  assert.deepEqual(spec.caps, ["SETGID", "SETUID", "NET_BIND_SERVICE"]);
  assert.equal(spec.noNewPrivileges, true);
  assert.equal(spec.labels[LABELS.profile], "STANDARD");
  assert.ok(machine.execs.every((e) => !(e.cmd.join(" ").includes("sudoers") || e.cmd.join(" ").includes("chown"))), "nothing grants or needs root");
  assert.equal(service.view("s1")!.profile, "STANDARD");
  // a second machine from the same recipe: no build, so no PULLING
  const rec2 = recorder();
  const second = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => std(), publish: rec2.publish, log: () => undefined });
  await second.handle({ sessionId: "s2", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", purpose: "LEARN", minutes: 30, requestedAt: new Date().toISOString() });
  assert.deepEqual(rec2.statuses(), ["STARTING:BOOTING", "STARTING:SETUP", "READY"]);
  assert.equal(lab.commits.length, 1);
});

test("a ROOT session grants sudo as root when it starts (never baked), then runs the setup script as root", async () => {
  const lab = new FakeLab();
  const rec = recorder();
  const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => root(), publish: rec.publish, log: () => undefined });
  await service.handle({ sessionId: "s1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes: 30, requestedAt: new Date().toISOString() });
  assert.deepEqual(rec.statuses(), ["STARTING:BOOTING", "STARTING:SETUP", "READY"]);
  const execs = lab.machines[0].execs;
  const grant = execs.findIndex((e) => e.cmd.join(" ").includes("/etc/sudoers.d/learner"));
  const setup = execs.findIndex((e) => scriptOf(e) === "echo setting-up");
  assert.ok(grant >= 0 && setup > grant, "the rule is written before the setup script");
  assert.deepEqual([execs[grant].user, execs[grant].cmd.slice(-2)], ["root", SUDOERS_RULE]);
  assert.equal(lab.specs[0].image, "cinx-lab-env-ubuntu-base:1", "no recipe: the base image as it is");
  assert.deepEqual(lab.specs[0].caps, MACHINE_CAPS);
  assert.equal(lab.specs[0].labels[LABELS.profile], "ROOT");
});

test("ROOT on runc without the flag is FAILED with a clear detail and makes no machine; STANDARD with a setup script is FAILED too", async () => {
  for (const [bundle, re] of [[root(), /needs the runsc runtime/], [std({ setupScript: "id" }), /no setup script/]] as const) {
    const lab = new FakeLab();
    const rec = recorder();
    const service = new SessionService({ lab, catalog: envCatalog, config: config({ allowRootOnRunc: false }), bundle: async () => bundle, publish: rec.publish, log: () => undefined });
    await service.handle({ sessionId: "s1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes: 30, requestedAt: new Date().toISOString() });
    assert.deepEqual(rec.statuses(), ["FAILED:FAILED"]);
    assert.match(rec.updates[0].detail!, re);
    assert.equal(lab.machines.length, 0);
    assert.equal(service.size, 0);
  }
});

test("a recipe build that fails is the session's FAILED, with the build log's tail for the instructor", async () => {
  const lab = new FakeLab((req) => (scriptOf(req)?.startsWith("set -euo pipefail") ? { exitCode: 100, stdout: "E: Unable to locate package nginx\n" } : undefined));
  const rec = recorder();
  const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => std(), publish: rec.publish, log: () => undefined });
  await service.handle({ sessionId: "s1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes: 30, requestedAt: new Date().toISOString() });
  assert.deepEqual(rec.statuses(), ["STARTING:PULLING", "FAILED:FAILED"]);
  assert.match(rec.updates.at(-1)!.detail!, /The recipe could not be built.*Unable to locate package nginx/s);
});

test("checks run as checker on STANDARD and as root on ROOT; the same job reports each step", async () => {
  for (const [bundle, user] of [[std(), "checker"], [root(), "root"]] as const) {
    const lab = new FakeLab();
    const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => bundle, publish: async () => undefined, log: () => undefined });
    await service.handle({ sessionId: "sess-1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes: 30, requestedAt: new Date().toISOString() });
    const machine = lab.machines.at(-1)!;
    const before = machine.execs.length;
    const res = await runEnvironmentJob(envJob, { sessions: service, catalog: envCatalog, bundle: async () => bundle });
    assert.equal(res.outcome, "OK");
    const checks = machine.execs.slice(before);
    assert.equal(checks.length, 2);
    assert.ok(checks.every((e) => e.user === user), `${user}: ${checks.map((e) => e.user)}`);
  }
});

test("the instructor's check on STANDARD: checks as checker, solves as learner, no setup phase; ROOT keeps root for all and its setup", async () => {
  for (const [bundle, check, solve, setup] of [[std(), "checker", "learner", false], [root(), "root", "root", true]] as const) {
    const lab = new FakeLab();
    const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => bundle, publish: async () => undefined, log: () => undefined });
    const res = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }, { sessions: service, catalog: envCatalog, bundle: async () => bundle });
    assert.equal(res.outcome, "OK");
    assert.equal(res.environmentCheck!.setupOk, true);
    const machine = lab.machines.at(-1)!;
    const byScript = (s: string) => machine.execs.filter((e) => scriptOf(e) === s).map((e) => e.user);
    assert.deepEqual(byScript(envBundle.steps[0].checkScript), [check, check]);
    assert.deepEqual(byScript(envBundle.steps[0].solveScript), [solve]);
    assert.equal(machine.execs.some((e) => scriptOf(e) === "echo setting-up"), setup);
    assert.ok(machine.removed);
  }
});

test("a throwaway machine that cannot be made is the instructor's result (setup failed, with the reason), not a runner fault", async () => {
  const lab = new FakeLab();
  const service = new SessionService({ lab, catalog: envCatalog, config: config({ allowRootOnRunc: false }), bundle: async () => root(), publish: async () => undefined, log: () => undefined });
  const res = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }, { sessions: service, catalog: envCatalog, bundle: async () => root() });
  assert.equal(res.outcome, "OK");
  assert.equal(res.environmentCheck!.setupOk, false);
  assert.match(res.environmentCheck!.setupLog!, /needs the runsc runtime/);
  assert.equal(res.environmentCheck!.steps.length, 2);
  await flush();
});

test("recovery reads the profile label: a machine without it predates the profiles and was ROOT", async () => {
  const lab = new FakeLab();
  const now = Date.now();
  const marker = new Date(now + 3_600_000).toISOString();
  lab.attached.set("old", new (await import("./lab-fixtures.ts")).FakeMachine("old", () => ({ stdout: marker })));
  lab.attached.set("new", new (await import("./lab-fixtures.ts")).FakeMachine("new", () => ({ stdout: marker })));
  const info = (id: string, labels: Record<string, string>) => ({ id, name: id, labels: { "cinx.runner": "1", ...labels }, createdMs: now, running: true });
  lab.listed = [info("old", { [LABELS.session]: "sess-old" }), info("new", { [LABELS.session]: "sess-new", [LABELS.profile]: "STANDARD" })];
  const service = new SessionService({ lab, catalog: envCatalog, config: config(), bundle: async () => std(), publish: async () => undefined, log: () => undefined });
  await service.recover();
  assert.equal(service.view("sess-old")!.profile, "ROOT");
  assert.equal(service.view("sess-new")!.profile, "STANDARD");
  service.shutdown();
});
