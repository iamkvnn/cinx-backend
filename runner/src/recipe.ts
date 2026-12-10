import { createHash, randomUUID } from "node:crypto";
import { posix } from "node:path";
import type { Config } from "./config.js";
import { failures, recipeBuildSeconds, recipeCache, since } from "./metrics.js";
import { APP_ID, PACKAGE_NAME, SERVICE_CAPABILITIES, SUPERVISOR_ONLY_CAPS, type EnvCatalog, type EnvImage, type MachineProfile, type RecipeService } from "./envcatalog.js";
import { MACHINE_CAPS } from "./labdocker.js";
import { BUILD_NAME_PREFIX, MACHINE_ENV, RECIPE_REPO, type LabDocker, type Machine, type MachineSpec } from "./labmachine.js";
import { ALL_SCRIPTS, BUILD_DIR, ENTRYPOINT_SCRIPT, FINALIZE_SCRIPT, HANDLER_SCRIPT, LABCTL_SCRIPT, LIB_SCRIPT, PREPARE_SCRIPT } from "./labscripts.js";
import { runScript } from "./scripts.js";
import { Semaphore } from "./semaphore.js";
import { tarArchive, type TarEntry } from "./tar.js";
import type { EnvironmentBundle } from "./types.js";

/**
 * STANDARD machines are prepared from a recipe by the runner's own script (never instructor code as root) and cached as an
 * image per key: a build container on its own network with the proxy and only the capabilities apt needs, then `docker commit`
 * (the Dev Container Features pattern). A session then starts from that image with no root step.
 */

export interface RecipeFile {
  path: string;
  content: string;
  executable: boolean;
}

/** `boot`: the supervisor starts it with the machine; `learnerRestarts`: labctl reload and restart are allowed (status always is). */
export interface RecipeServiceChoice {
  id: string;
  learnerEditable: boolean;
  boot: boolean;
  learnerRestarts: boolean;
}

/** The lab's own program: `command` run as learner from `dir` (relative to the work dir) at boot; `port` is offered to the preview. */
export interface RecipeApp {
  command: string;
  dir: string;
  port: number | null;
}

export interface Recipe {
  packages: string[];
  services: RecipeServiceChoice[];
  files: RecipeFile[];
  learnerScript: string;
  app: RecipeApp | null;
}

/** Why a machine cannot be made, in words an instructor can act on. Becomes the FAILED detail. */
export class MachineSetupError extends Error {}

export const emptyRecipe = (): Recipe => ({ packages: [], services: [], files: [], learnerScript: "", app: null });

export const isEmptyRecipe = (r: Recipe) => r.packages.length === 0 && r.services.length === 0 && r.files.length === 0 && r.learnerScript.trim() === "" && r.app === null;

/** The capabilities apt, dpkg and `runuser` need while a recipe image is built; nothing a service keeps at run time. */
export const BUILD_CAPS = ["CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID", "KILL", "SETGID", "SETUID", "SYS_CHROOT", "AUDIT_WRITE"];

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** A recipe from a bundle, checked against the catalog again (the bundle is not trusted blindly); throws a MachineSetupError naming the field. */
export function normalizeRecipe(catalog: EnvCatalog, imageId: string, raw: unknown): Recipe {
  if (raw === null || raw === undefined) return emptyRecipe();
  if (!isObject(raw)) throw new MachineSetupError("recipe is not an object");
  const rc = catalog.recipe;
  const fail = (field: string, why: string): never => {
    throw new MachineSetupError(`recipe.${field}: ${why}`);
  };
  const packages: string[] = [];
  for (const p of (raw.packages as unknown[] | undefined) ?? []) {
    if (typeof p !== "string" || !PACKAGE_NAME.test(p)) fail("packages", `"${String(p).slice(0, 40)}" is not a package name`);
    if (!rc.packages.includes(p as string)) fail("packages", `${p} is not offered`);
    if (!packages.includes(p as string)) packages.push(p as string);
  }
  if (packages.length > rc.maxPackages) fail("packages", `at most ${rc.maxPackages}`);
  const image = catalog.images.get(imageId);
  const services: Recipe["services"] = [];
  for (const s of (raw.services as unknown[] | undefined) ?? []) {
    if (!isObject(s) || typeof s.id !== "string") fail("services", "an entry has no id");
    const id = (s as { id: string }).id;
    const def = rc.services.get(id);
    if (!def) fail("services", `${id} is not offered`);
    if (def!.images && !def!.images.includes(imageId)) fail("services", `${id} is not offered on ${image?.id ?? imageId}`);
    if (services.some((x) => x.id === id)) fail("services", `${id} is listed twice`);
    const flag = (key: string) => (s as Record<string, unknown>)[key] !== false;
    services.push({ id, learnerEditable: flag("learnerEditable"), boot: flag("boot"), learnerRestarts: flag("learnerRestarts") });
  }
  const files: RecipeFile[] = [];
  const rawFiles = (raw.files as unknown[] | undefined) ?? [];
  if (rawFiles.length > rc.maxFiles) fail("files", `at most ${rc.maxFiles}`);
  for (const f of rawFiles) {
    if (!isObject(f) || typeof f.path !== "string" || typeof f.content !== "string") fail("files", "an entry needs a path and content");
    const { path, content } = f as { path: string; content: string };
    const clean = posix.normalize(path);
    if (!path || path.length > 512 || path.includes("\0") || path.startsWith("/") || clean !== path || clean.split("/").some((seg) => seg === ".." || seg === "." || seg === "")) fail("files", `"${path.slice(0, 60)}" is not a clean relative path`);
    if (content.includes("\0")) fail("files", `${path} is not text`);
    if (Buffer.byteLength(content) > rc.maxFileBytes) fail("files", `${path} is over ${rc.maxFileBytes} bytes`);
    if (files.some((x) => x.path === path)) fail("files", `${path} is listed twice`);
    files.push({ path, content, executable: (f as { executable?: unknown }).executable === true });
  }
  for (const a of files) for (const b of files) if (a !== b && b.path.startsWith(`${a.path}/`)) fail("files", `${a.path} is a file and also a directory`);
  const learnerScript = typeof raw.learnerScript === "string" ? raw.learnerScript : "";
  if (Buffer.byteLength(learnerScript) > rc.maxLearnerScriptBytes) fail("learnerScript", `over ${rc.maxLearnerScriptBytes} bytes`);
  if (learnerScript.includes("\0")) fail("learnerScript", "is not text");
  return { packages, services, files, learnerScript, app: normalizeApp(catalog, raw.app, fail) };
}

function normalizeApp(catalog: EnvCatalog, raw: unknown, fail: (field: string, why: string) => never): RecipeApp | null {
  if (raw === null || raw === undefined) return null;
  if (!isObject(raw) || typeof raw.command !== "string" || !raw.command.trim()) return fail("app", "needs a command");
  const command = raw.command.trim();
  if (command.length > catalog.recipe.app.maxCommandChars) fail("app.command", `over ${catalog.recipe.app.maxCommandChars} characters`);
  if (/[\0\n\r]/.test(command)) fail("app.command", "is one line of text");
  const dir = typeof raw.dir === "string" ? raw.dir.trim().replace(/\/+$/, "") : "";
  // the dir goes into the start script, so it holds only path characters
  if (dir && !/^[A-Za-z0-9._\/-]+$/.test(dir)) fail("app.dir", "may hold letters, digits, dot, dash, underscore and slash only");
  if (dir && (dir.startsWith("/") || posix.normalize(dir) !== dir || dir.split("/").some((seg) => seg === ".." || seg === "." || seg === "") || dir.includes("\0"))) fail("app.dir", `"${dir.slice(0, 60)}" is not a clean relative path`);
  const port = raw.port === null || raw.port === undefined ? null : Number(raw.port);
  if (port !== null && !(Number.isInteger(port) && port >= 1 && port <= 65535)) fail("app.port", "is not a port");
  return { command, dir, port };
}

/** The recipe's services plus the ones the image itself boots (ubuntu-postgres starts PostgreSQL), which a STANDARD machine lets the supervisor start. */
export function effectiveServices(catalog: EnvCatalog, image: EnvImage, recipe: Recipe): Recipe["services"] {
  const out = [...recipe.services];
  for (const id of image.services) if (catalog.recipe.services.has(id) && !out.some((s) => s.id === id)) out.push({ id, learnerEditable: false, boot: true, learnerRestarts: true });
  return out;
}

/** What a service gets as ambient capabilities: its catalog capabilities less the ones that are the supervisor's or file-ownership overrides. */
export function ambientCaps(def: RecipeService): string[] {
  return def.capabilities.filter((c) => !SUPERVISOR_ONLY_CAPS.includes(c));
}

/**
 * The container's capabilities for STANDARD, in a fixed order: SETUID and SETGID for the supervisor to drop to each service's
 * user (only when there is a service), plus every service's ambient capabilities. Never CHOWN, DAC_OVERRIDE or FOWNER.
 */
export function capabilityUnion(catalog: EnvCatalog, services: { id: string }[], app = false): string[] {
  // the supervisor drops to each service's user, and to learner for the lab's own app, which keeps nothing
  if (services.length === 0 && !app) return [];
  const set = new Set<string>(["SETUID", "SETGID"]);
  for (const s of services) for (const c of ambientCaps(catalog.recipe.services.get(s.id) as RecipeService)) set.add(c);
  return (SERVICE_CAPABILITIES as readonly string[]).filter((c) => set.has(c));
}

export interface MachinePlan {
  profile: MachineProfile;
  image: EnvImage;
  recipe: Recipe;
  services: Recipe["services"];
  /** Capabilities of the container. */
  caps: string[];
  noNewPrivileges: boolean;
  /** Run from a recipe image (every STANDARD machine, and a ROOT one with a recipe); else the base image as it is. */
  useRecipeImage: boolean;
  /** A line to log: ROOT allowed on runc only by the dev flag. */
  warning: string | null;
}

/** What a bundle's machine is, and the refusals that come first: a ROOT machine on the wrong runtime, a setup script on STANDARD, a bad recipe. */
export function planMachine(bundle: EnvironmentBundle, catalog: EnvCatalog, config: Config): MachinePlan {
  const env = bundle.environment;
  const profile = (env.profile ?? "STANDARD") as MachineProfile;
  if (profile !== "STANDARD" && profile !== "ROOT") throw new MachineSetupError(`unknown machine profile ${String(profile)}`);
  const image = catalog.images.get(env.imageId);
  if (!image) throw new MachineSetupError(`the catalog has no image ${env.imageId}`);
  const rules = catalog.profiles[profile];
  const recipe = normalizeRecipe(catalog, env.imageId, env.recipe);
  let warning: string | null = null;
  if (profile === "STANDARD" && env.setupScript.trim()) throw new MachineSetupError("A STANDARD machine takes no setup script: it would run as root. Use a recipe.");
  if (profile === "ROOT" && rules.runtime && config.docker.containerRuntime !== rules.runtime) {
    if (!config.lab.allowRootOnRunc) {
      throw new MachineSetupError(`A ROOT machine needs the ${rules.runtime} runtime (gVisor); this runner uses ${config.docker.containerRuntime}. Set RUNNER_CONTAINER_RUNTIME=${rules.runtime}, or RUNNER_ALLOW_ROOT_ON_RUNC=true for development only.`);
    }
    warning = `ROOT machine on ${config.docker.containerRuntime} (RUNNER_ALLOW_ROOT_ON_RUNC=true): the learner is root in effect, for development only`;
  }
  const services = effectiveServices(catalog, image, recipe);
  const root = profile === "ROOT";
  return {
    profile,
    image,
    recipe,
    services,
    caps: root ? MACHINE_CAPS : capabilityUnion(catalog, services, recipe.app !== null),
    noNewPrivileges: !root,
    useRecipeImage: !root || !isEmptyRecipe(recipe),
    warning,
  };
}

const sha = (text: string) => createHash("sha256").update(text).digest("hex");

/**
 * The cache key of a recipe image: the runner's scripts, the base image's content id, the work dir, the recipe and the
 * definitions of its services. Learning's own `recipeHash` is not the key: a rebuilt base or a changed script must rebuild.
 */
export function recipeKey(catalog: EnvCatalog, plan: MachinePlan, baseImageId: string, workDir: string): string {
  const services = plan.services.map((s) => ({ ...s, def: catalog.recipe.services.get(s.id) }));
  // the app is in plan.recipe, so its command, dir and port are part of the key
  return sha(JSON.stringify({ scripts: sha(Object.values(ALL_SCRIPTS).join("\0")), base: baseImageId, image: plan.image.id, workDir, recipe: { ...plan.recipe, services: undefined }, services })).slice(0, 24);
}

const OWNER = { uid: 0, gid: 0 };
const LEARNER = { uid: 1000, gid: 1000 };

/** What the build container is given: the trusted inputs under /tmp/lab-build (root) and the recipe's files under the work dir (learner). */
/**
 * The lab's own program as a service the supervisor runs: as learner, no capability, its command in a file of its own (never
 * pasted into a script), started detached in its directory, stopped by its process group.
 */
export function appService(app: RecipeApp, workDir: string): RecipeService & { command: string } {
  const lib = `/usr/local/lib/lab/svc/${APP_ID}`;
  const where = app.dir ? `${workDir}/${app.dir}` : workDir;
  return {
    id: APP_ID,
    label: "Ứng dụng của bài",
    description: "",
    user: "learner",
    dirs: [],
    files: [],
    prepare: "",
    images: null,
    packages: [],
    start: `cd '${where}' || { echo "app: ${where} does not exist" >&2; exit 1; }\nsetsid bash ${lib}/command </dev/null >>/tmp/lab-app.log 2>&1 &\necho $! > /tmp/lab-app.pid`,
    reload: `bash ${lib}/stop\nsleep 0.3\nbash ${lib}/start`,
    stop: `[ -s /tmp/lab-app.pid ] && kill -TERM -- "-$(cat /tmp/lab-app.pid)" 2>/dev/null\nrm -f /tmp/lab-app.pid\nexit 0`,
    test: "true",
    editable: [],
    ports: app.port ? [app.port] : [],
    capabilities: [],
    command: app.command,
  };
}

export function buildArchives(catalog: EnvCatalog, plan: MachinePlan, workDir: string): { inputs: Buffer; files: Buffer } {
  const catalogDefs = plan.services.map((s) => catalog.recipe.services.get(s.id) as RecipeService);
  const app = plan.recipe.app ? appService(plan.recipe.app, workDir) : null;
  const defs: RecipeService[] = app ? [...catalogDefs, app] : catalogDefs;
  // the app always boots and the learner may always restart it: it is their own program
  const choices = [...plan.services, ...(app ? [{ id: APP_ID, learnerEditable: false, boot: true, learnerRestarts: true }] : [])];
  const packages = [...new Set([...plan.recipe.packages, ...catalogDefs.flatMap((d) => d.packages)])].sort();
  const editable = plan.services.filter((s) => s.learnerEditable).flatMap((s) => (catalog.recipe.services.get(s.id) as RecipeService).editable);
  const dir = (path: string, mode = 0o755, owner = OWNER): TarEntry => ({ path, mode, ...owner });
  const file = (path: string, content: string, mode = 0o644): TarEntry => ({ path, content, mode, ...OWNER });
  const rel = BUILD_DIR.replace(/^\/tmp\//, "");
  const inputs: TarEntry[] = [
    dir(rel),
    dir(`${rel}/assets`),
    dir(`${rel}/assets/svc`),
    file(`${rel}/packages`, packages.map((p) => `${p}\n`).join("")),
    file(`${rel}/services`, choices.map((s) => `${s.id}\n`).join("")),
    file(`${rel}/boot`, choices.filter((s) => s.boot).map((s) => `${s.id}\n`).join("")),
    file(`${rel}/restartable`, choices.filter((s) => s.learnerRestarts).map((s) => `${s.id}\n`).join("")),
    file(`${rel}/owned`, defs.flatMap((d) => [...d.dirs.map((p) => `${d.user} d ${p}\n`), ...d.files.map((p) => `${d.user} f ${p}\n`)]).join("")),
    file(`${rel}/editable`, editable.map((p) => `${p}\n`).join("")),
    file(`${rel}/workdir`, `${workDir}\n`),
    file(`${rel}/assets/entrypoint`, ENTRYPOINT_SCRIPT, 0o755),
    file(`${rel}/assets/handler`, HANDLER_SCRIPT, 0o755),
    file(`${rel}/assets/lib.sh`, LIB_SCRIPT, 0o755),
    file(`${rel}/assets/labctl`, LABCTL_SCRIPT, 0o755),
  ];
  for (const d of defs) {
    inputs.push(dir(`${rel}/assets/svc/${d.id}`));
    for (const key of ["start", "reload", "stop", "test"] as const) inputs.push(file(`${rel}/assets/svc/${d.id}/${key}`, `#!/bin/bash\n${d[key]}\n`, 0o755));
    inputs.push(file(`${rel}/assets/svc/${d.id}/ports`, d.ports.map((p) => `${p}\n`).join("")));
    inputs.push(file(`${rel}/assets/svc/${d.id}/user`, `${d.user}\n`));
    // setpriv's syntax: +cap_a,+cap_b; empty when the service needs none
    inputs.push(file(`${rel}/assets/svc/${d.id}/ambient`, ambientCaps(d).map((c) => `+${c.toLowerCase()}`).join(",")));
    if (d.prepare) inputs.push(file(`${rel}/assets/svc/${d.id}/prepare`, `#!/bin/bash\n${d.prepare}\n`, 0o755));
  }
  if (app) inputs.push(file(`${rel}/assets/svc/${APP_ID}/command`, `${app.command}\n`, 0o644));
  // directories below /home/learner are the learner's; /home and /home/learner themselves already exist and are left alone
  const base = workDir.replace(/^\//, "");
  const paths = [`${base}/.keep`, ...plan.recipe.files.map((f) => `${base}/${f.path}`)];
  const dirs = new Set<string>();
  for (const p of paths) {
    const segs = p.split("/").slice(0, -1);
    for (let i = 3; i <= segs.length; i++) dirs.add(segs.slice(0, i).join("/"));
  }
  const learnerDirs = [...dirs].sort((a, b) => a.split("/").length - b.split("/").length || a.localeCompare(b)).map((d) => dir(d, 0o755, LEARNER));
  const learnerFiles = plan.recipe.files.map((f): TarEntry => ({ path: `${base}/${f.path}`, content: f.content, mode: f.executable ? 0o755 : 0o644, ...LEARNER }));
  return { inputs: tarArchive(inputs), files: tarArchive([...learnerDirs, ...learnerFiles]) };
}

/** A failed recipe build: the step and the tail of its log. */
export class RecipeBuildError extends MachineSetupError {}

export interface RecipeBuilder {
  /** The image tag a machine of this plan starts from; builds it (once per key, others wait) when it is not there. `onBuild` is called when a build is needed. */
  ensure(plan: MachinePlan, workDir: string, onBuild?: () => void): Promise<string>;
}

const DAY_MS = 86_400_000;

export class RecipeImages implements RecipeBuilder {
  private readonly inflight = new Map<string, Promise<void>>();
  private readonly builds: Semaphore;

  constructor(
    private readonly lab: LabDocker,
    private readonly catalog: EnvCatalog,
    private readonly config: Config,
    private readonly log: (message: string) => void = console.log,
    private readonly now: () => number = Date.now,
  ) {
    this.builds = new Semaphore(config.lab.maxRecipeBuilds);
  }

  async ensure(plan: MachinePlan, workDir: string, onBuild?: () => void): Promise<string> {
    const baseId = await this.lab.imageId(plan.image.image);
    if (!baseId) throw new MachineSetupError(`image ${plan.image.image} is missing: run images/build.sh env`);
    const key = recipeKey(this.catalog, plan, baseId, workDir);
    const ref = `${RECIPE_REPO}:${key}`;
    if (await this.lab.hasImage(ref)) recipeCache.inc({ result: "hit" });
    else {
      recipeCache.inc({ result: "built" });
      onBuild?.();
      let build = this.inflight.get(key);
      if (!build) {
        build = this.builds
          .run(async () => {
            if (await this.lab.hasImage(ref)) return;
            const mark = performance.now();
            try {
              await this.build(plan, workDir, key, ref);
              recipeBuildSeconds.observe({ result: "ok" }, since(mark));
            } catch (err) {
              recipeBuildSeconds.observe({ result: "failed" }, since(mark));
              failures.inc({ reason: "recipe_build" });
              throw err;
            }
          })
          .finally(() => this.inflight.delete(key));
        this.inflight.set(key, build);
      }
      await build;
    }
    await this.lab.markImageUsed(ref, Math.floor(this.now() / DAY_MS)).catch((err) => this.log(`marking ${ref} as used failed: ${err?.message ?? err}`));
    return ref;
  }

  private async build(plan: MachinePlan, workDir: string, key: string, ref: string) {
    const { catalog, config, lab } = this;
    const started = this.now();
    const deadline = started + config.lab.recipeBuildTimeoutSec * 1000;
    const left = () => Math.max(1, Math.floor((deadline - this.now()) / 1000));
    const { inputs, files } = buildArchives(catalog, plan, workDir);
    const spec: MachineSpec = {
      image: plan.image.image,
      name: `${BUILD_NAME_PREFIX}${key.slice(0, 12)}-${randomUUID().slice(0, 6)}`,
      hostname: "lab-build",
      workDir,
      containerRuntime: config.docker.containerRuntime,
      cpus: catalog.machine.cpus,
      memoryMb: catalog.machine.memoryMb,
      diskMb: catalog.machine.diskMb,
      pidsLimit: catalog.machine.pidsLimit,
      labels: { "cinx.runner": "1" },
      env: MACHINE_ENV,
      caps: BUILD_CAPS,
      noNewPrivileges: true,
      entrypoint: ["sleep", "infinity"],
    };
    await lab.ensureInfra();
    this.log(`building recipe image ${ref} on ${plan.image.image}`);
    const machine: Machine = await lab.createMachine(spec);
    try {
      await machine.putArchive("/tmp", inputs);
      await machine.putArchive("/", files);
      const step = async (what: string, script: string, user: string) => {
        const res = await runScript(machine, script, { timeoutSec: left(), tailBytes: 4096, cwd: workDir, user });
        if (!res.ok) throw new RecipeBuildError(`The recipe could not be built: ${what} ${res.timedOut ? "timed out" : `failed (exit ${res.exitCode})`}.\n${res.output}`.slice(-2048));
      };
      await step("installing packages and the supervisor", PREPARE_SCRIPT, "root");
      if (plan.recipe.learnerScript.trim()) await step("the learner script", plan.recipe.learnerScript, "learner");
      await step("finishing the image", FINALIZE_SCRIPT, "root");
      await lab.commit(machine, ref, [`ENTRYPOINT ["/usr/local/lib/lab/entrypoint"]`, "CMD []", `LABEL cinx.runner.recipe=${key}`]);
    } finally {
      await machine.remove().catch((err) => this.log(`removing build container ${spec.name} failed: ${err?.message ?? err}`));
    }
    this.log(`built recipe image ${ref} in ${Math.round((this.now() - started) / 1000)}s`);
  }

  /** Removes recipe images unused for `recipeImageGcDays` days and used by no container; returns how many. */
  async gc(): Promise<number> {
    const cutoff = this.now() - this.config.lab.recipeImageGcDays * DAY_MS;
    let removed = 0;
    for (const img of await this.lab.listRecipeImages()) {
      if (img.inUse || img.lastUsedMs >= cutoff || this.inflight.has(img.ref.slice(img.ref.lastIndexOf(":") + 1))) continue;
      await this.lab.removeImage(img.id).then(
        () => {
          removed++;
          this.log(`removed recipe image ${img.ref}, last used ${new Date(img.lastUsedMs).toISOString().slice(0, 10)}`);
        },
        (err) => this.log(`removing recipe image ${img.ref} failed: ${err?.message ?? err}`),
      );
    }
    return removed;
  }
}
