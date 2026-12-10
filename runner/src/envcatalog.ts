import { existsSync, readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parse } from "yaml";
import { config } from "./config.js";

/** contracts/labs/cinx-lab-environments.yaml as far as the runner needs it: machine size, script limits, images. */
export interface EnvImage {
  id: string;
  image: string;
  /** Daemons the image starts at boot; informational, the image's own entrypoint starts them. */
  services: string[];
}

/** A service a recipe may run (catalog `recipe.services`): how the supervisor starts, reloads, stops and tests it. */
export interface RecipeService {
  id: string;
  label: string;
  description: string;
  /** The user the supervisor drops to; never root. */
  user: string;
  /** Made the user's at build time, after `prepare` (root, build time only). */
  dirs: string[];
  files: string[];
  prepare: string;
  /** Images that offer it; null means every image. */
  images: string[] | null;
  packages: string[];
  start: string;
  reload: string;
  stop: string;
  test: string;
  editable: string[];
  ports: number[];
  capabilities: string[];
}

/** The catalog's `recipe` section: what a STANDARD recipe may contain. */
export interface RecipeCatalog {
  maxPackages: number;
  maxFiles: number;
  maxFileBytes: number;
  maxLearnerScriptBytes: number;
  /** The package names a recipe may add; `packageInfo` carries Studio's category, description and preinstalled images. */
  packages: string[];
  packageInfo: RecipePackage[];
  services: Map<string, RecipeService>;
  /** The lab's own program: who runs it and how long its command may be. */
  app: { user: string; maxCommandChars: number };
}

export interface RecipePackage {
  name: string;
  category: string;
  description: string;
  preinstalled: string[];
}

export type MachineProfile = "STANDARD" | "ROOT";

/** Capabilities a service may ask the supervisor for; anything else in the catalog stops the runner at start-up. */
export const SERVICE_CAPABILITIES = ["CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID", "KILL", "SETGID", "SETUID", "NET_BIND_SERVICE", "AUDIT_WRITE", "SYS_CHROOT"] as const;

/** Capabilities a service may be listed with but never keeps: file-ownership overrides a non-root service has no use for, and the two the supervisor itself needs to drop privileges. */
export const SUPERVISOR_ONLY_CAPS = ["SETUID", "SETGID", "CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID"];

export const SERVICE_ID = /^[a-z][a-z0-9-]{0,31}$/;
export const USER_NAME = /^[a-z_][a-z0-9_-]{0,31}$/;
/** The service id of the lab's own program (recipe `app`); no catalog service may take it. */
export const APP_ID = "app";
export const PACKAGE_NAME = /^[a-z0-9][a-z0-9.+-]{0,63}$/;

/** A profile of the catalog's `profiles` section: who may sudo and which user runs the check and solve scripts. */
export interface ProfileRules {
  learnerSudo: boolean;
  setupScript: boolean;
  checkUser: string;
  solveUser: string;
  /** The runtime a machine of this profile requires, when the catalog names one. */
  runtime?: string;
}

export interface EnvCatalog {
  profiles: Record<MachineProfile, ProfileRules>;
  recipe: RecipeCatalog;
  /** `maxTerminals`: shells one socket may hold; `archiveMaxMb`: the largest work dir download. */
  machine: { cpus: number; memoryMb: number; diskMb: number; pidsLimit: number; user: string; workDir: string; maxTerminals: number; archiveMaxMb: number };
  session: { defaultMinutes: number; maxMinutes: number; idleMinutes: number; authorIdleMinutes: number };
  scripts: { setupTimeoutSec: number; checkTimeoutSec: number; solveTimeoutSec: number; messageChars: number };
  egress: string[];
  images: Map<string, EnvImage>;
}

const here = dirname(fileURLToPath(import.meta.url));

/** Where the catalog is read from: the configured file, a build copy beside the package, or the repository's contracts. */
export function environmentsPath(explicit = config.lab.environmentsFile) {
  const candidates = [explicit, resolve(here, "../contracts/cinx-lab-environments.yaml"), resolve(here, "../../contracts/labs/cinx-lab-environments.yaml")];
  const found = candidates.find((p) => p && existsSync(p));
  if (!found) throw new Error(`environment catalog not found; tried ${candidates.filter(Boolean).join(", ")}`);
  return found;
}

/** Parses the catalog text; throws on a file the runner could not use. */
export function parseEnvironments(text: string): EnvCatalog {
  const doc = parse(text) as Record<string, Record<string, unknown> & unknown[]> & { images?: Record<string, unknown>[]; egress?: string[] };
  const problems: string[] = [];
  const num = (group: string, key: string) => {
    const v = Number((doc[group] as Record<string, unknown> | undefined)?.[key]);
    if (!Number.isFinite(v) || v <= 0) problems.push(`${group}.${key} is missing`);
    return v;
  };
  const machine = {
    cpus: num("machine", "cpus"),
    memoryMb: num("machine", "memoryMb"),
    diskMb: num("machine", "diskMb"),
    pidsLimit: num("machine", "pidsLimit"),
    user: String((doc.machine as Record<string, unknown> | undefined)?.user ?? ""),
    workDir: String((doc.machine as Record<string, unknown> | undefined)?.workDir ?? ""),
    maxTerminals: num("machine", "maxTerminals"),
    archiveMaxMb: num("machine", "archiveMaxMb"),
  };
  if (!machine.user || !machine.workDir.startsWith("/")) problems.push("machine.user or machine.workDir is missing");
  const session = {
    defaultMinutes: num("session", "defaultMinutes"),
    maxMinutes: num("session", "maxMinutes"),
    idleMinutes: num("session", "idleMinutes"),
    authorIdleMinutes: num("session", "authorIdleMinutes"),
  };
  const scripts = {
    setupTimeoutSec: num("scripts", "setupTimeoutSec"),
    checkTimeoutSec: num("scripts", "checkTimeoutSec"),
    solveTimeoutSec: num("scripts", "solveTimeoutSec"),
    messageChars: num("scripts", "messageChars"),
  };
  const images = new Map<string, EnvImage>();
  for (const raw of doc.images ?? []) {
    const id = String(raw.id);
    const image = String(raw.image ?? "");
    if (!image) problems.push(`${id}: no image`);
    images.set(id, { id, image, services: ((raw.services as string[] | undefined) ?? []).map(String) });
  }
  if (images.size === 0) problems.push("the catalog lists no image");
  const profiles = parseProfiles(doc.profiles as Record<string, Record<string, unknown>> | undefined, problems);
  const recipe = parseRecipeCatalog(doc.recipe as Record<string, unknown> | undefined, images, problems);
  const egress = (doc.egress ?? []).map(String);
  if (egress.length === 0) problems.push("the catalog lists no egress host");
  if (problems.length) throw new Error(`environment catalog does not match the runner:\n- ${problems.join("\n- ")}`);
  return { profiles, recipe, machine, session, scripts, egress, images };
}

function parseProfiles(raw: Record<string, Record<string, unknown>> | undefined, problems: string[]): Record<MachineProfile, ProfileRules> {
  const one = (name: MachineProfile): ProfileRules => {
    const p = raw?.[name];
    if (!p) problems.push(`profiles.${name} is missing`);
    const user = (key: string) => {
      const v = String(p?.[key] ?? "");
      if (!/^[a-z][a-z0-9_-]{0,31}$/.test(v)) problems.push(`profiles.${name}.${key} is missing`);
      return v;
    };
    return { learnerSudo: p?.learnerSudo === true, setupScript: p?.setupScript === true, checkUser: user("checkUser"), solveUser: user("solveUser"), ...(p?.runtime ? { runtime: String(p.runtime) } : {}) };
  };
  return { STANDARD: one("STANDARD"), ROOT: one("ROOT") };
}

const cmd = (v: unknown) => (typeof v === "string" ? v.trim() : "");

function parseRecipeCatalog(raw: Record<string, unknown> | undefined, images: Map<string, EnvImage>, problems: string[]): RecipeCatalog {
  const int = (key: string) => {
    const v = Number(raw?.[key]);
    if (!Number.isInteger(v) || v <= 0) problems.push(`recipe.${key} is missing`);
    return v;
  };
  // a package is an object (name, category, description, preinstalled); a bare name is read too
  const packageInfo: RecipePackage[] = ((raw?.packages as unknown[] | undefined) ?? []).map((p) =>
    typeof p === "object" && p !== null
      ? { name: String((p as Record<string, unknown>).name ?? ""), category: String((p as Record<string, unknown>).category ?? "cli"), description: String((p as Record<string, unknown>).description ?? ""), preinstalled: (((p as Record<string, unknown>).preinstalled as unknown[] | undefined) ?? []).map(String) }
      : { name: String(p), category: "cli", description: "", preinstalled: [] });
  const packages = packageInfo.map((p) => p.name);
  for (const p of packages) if (!PACKAGE_NAME.test(p)) problems.push(`recipe.packages: "${p}" is not a package name`);
  const services = new Map<string, RecipeService>();
  for (const s of (raw?.services as Record<string, unknown>[] | undefined) ?? []) {
    const id = String(s.id);
    if (!SERVICE_ID.test(id)) problems.push(`recipe service "${id}" has an invalid id`);
    const svc: RecipeService = {
      id,
      label: String(s.label ?? id),
      description: String(s.description ?? ""),
      user: String(s.user ?? ""),
      dirs: ((s.dirs as unknown[] | undefined) ?? []).map(String),
      files: ((s.files as unknown[] | undefined) ?? []).map(String),
      prepare: typeof s.prepare === "string" ? s.prepare : "",
      images: Array.isArray(s.images) ? s.images.map(String) : null,
      packages: ((s.packages as unknown[] | undefined) ?? []).map(String),
      start: cmd(s.start),
      reload: cmd(s.reload),
      stop: cmd(s.stop),
      test: cmd(s.test),
      editable: ((s.editable as unknown[] | undefined) ?? []).map(String),
      ports: ((s.ports as unknown[] | undefined) ?? []).map(Number),
      capabilities: ((s.capabilities as unknown[] | undefined) ?? []).map(String),
    };
    if (services.has(id)) problems.push(`recipe service "${id}" is listed twice`);
    if (!USER_NAME.test(svc.user) || svc.user === "root") problems.push(`recipe service ${id}: user "${svc.user}" is missing or root`);
    if (id === APP_ID) problems.push(`recipe service id "${APP_ID}" is the lab's own program's`);
    for (const path of [...svc.dirs, ...svc.files]) if (!path.startsWith("/") || path.includes("..") || path.includes("\n") || path === "/") problems.push(`recipe service ${id}: owned path "${path}" is not absolute and clean`);
    for (const key of ["start", "reload", "stop", "test"] as const) if (!svc[key]) problems.push(`recipe service ${id}: ${key} is missing`);
    for (const p of svc.packages) if (!PACKAGE_NAME.test(p)) problems.push(`recipe service ${id}: "${p}" is not a package name`);
    for (const path of svc.editable) if (!path.startsWith("/") || path.includes("..") || path.includes("\n") || path === "/") problems.push(`recipe service ${id}: editable path "${path}" is not absolute and clean`);
    for (const port of svc.ports) if (!Number.isInteger(port) || port < 1 || port > 65535) problems.push(`recipe service ${id}: port ${port} is not a port`);
    for (const c of svc.capabilities) if (!(SERVICE_CAPABILITIES as readonly string[]).includes(c)) problems.push(`recipe service ${id}: capability ${c} is not one the supervisor may hold`);
    for (const img of svc.images ?? []) if (!images.has(img)) problems.push(`recipe service ${id}: image ${img} is not in the catalog`);
    services.set(id, svc);
  }
  const appRaw = (raw?.app as Record<string, unknown> | undefined) ?? {};
  const app = { user: String(appRaw.user ?? "learner"), maxCommandChars: Number(appRaw.maxCommandChars ?? 500) };
  if (app.user !== "learner") problems.push("recipe.app.user must be learner: the lab's program runs with the learner's rights only");
  return { maxPackages: int("maxPackages"), maxFiles: int("maxFiles"), maxFileBytes: int("maxFileBytes"), maxLearnerScriptBytes: int("maxLearnerScriptBytes"), packages, packageInfo, services, app };
}

export function loadEnvironments(path = environmentsPath()): EnvCatalog {
  return parseEnvironments(readFileSync(path, "utf8"));
}
