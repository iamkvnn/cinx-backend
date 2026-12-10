import { randomUUID } from "node:crypto";
import { failures, sessionStartSeconds, since } from "./metrics.js";
import type { DeliveryIo } from "./amqp.js";
import type { Config } from "./config.js";
import type { EnvCatalog, MachineProfile } from "./envcatalog.js";
import { FS_ROOT } from "./files.js";
import { MalformedMessage } from "./job.js";
import { LABELS, MACHINE_ENV, type LabDocker, type Machine, type MachineInfo, type MachineSpec } from "./labmachine.js";
import { MachineSetupError, planMachine, RecipeImages, type MachinePlan, type RecipeBuilder } from "./recipe.js";
import { runScript } from "./scripts.js";
import { Semaphore } from "./semaphore.js";
import type { Bundle, EnvironmentBundle } from "./types.js";

/** Sessions of ENVIRONMENT labs: the machine of a START, its timers, and its end. The runner keeps this in memory and rebuilds it from container labels after a restart. */

export type SessionStatus = "STARTING" | "READY" | "ENDED" | "FAILED";
export type EndReason = "STOPPED" | "EXPIRED" | "IDLE" | "FAILED";

/** LabSessionUpdatedPayload of the AsyncAPI file. */
export interface SessionUpdate {
  sessionId: string;
  status: SessionStatus;
  stage?: "PULLING" | "BOOTING" | "SETUP" | null;
  endReason?: EndReason | null;
  detail?: string | null;
  startedAt?: string | null;
  expiresAt?: string | null;
  occurredAt: string;
}

/** LabSessionRequestedPayload. A START carries what the runner needs to build the machine; a STOP only the id. */
export interface SessionRequest {
  sessionId: string;
  action: "START" | "STOP";
  lessonId?: string;
  releaseId?: string;
  contentHash?: string;
  purpose?: "LEARN" | "AUTHOR";
  minutes?: number;
  idleMinutes?: number;
  requestedAt: string;
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const nonEmpty = (v: unknown): v is string => typeof v === "string" && v.length > 0;

/** Parses and checks a LabSessionRequested body (no extra fields, ranges as in the contract); anything else is a MalformedMessage for the dead-letter queue. */
export function parseSessionRequest(content: Buffer): SessionRequest {
  let raw: unknown;
  try {
    raw = JSON.parse(content.toString("utf8"));
  } catch {
    throw new MalformedMessage("body is not JSON");
  }
  if (!isObject(raw)) throw new MalformedMessage("body is not an object");
  const allowed = new Set(["sessionId", "action", "lessonId", "releaseId", "contentHash", "purpose", "minutes", "idleMinutes", "requestedAt"]);
  const extra = Object.keys(raw).filter((k) => !allowed.has(k));
  if (extra.length) throw new MalformedMessage(`unknown fields: ${extra.join(", ")}`);
  if (!nonEmpty(raw.sessionId)) throw new MalformedMessage("sessionId is missing");
  if (raw.action !== "START" && raw.action !== "STOP") throw new MalformedMessage("action is not START or STOP");
  if (!nonEmpty(raw.requestedAt) || Number.isNaN(Date.parse(raw.requestedAt))) throw new MalformedMessage("requestedAt is not a date-time");
  if (raw.action === "START") {
    for (const key of ["lessonId", "releaseId", "contentHash"] as const) if (!nonEmpty(raw[key])) throw new MalformedMessage(`${key} is missing`);
    if (!Number.isInteger(raw.minutes) || (raw.minutes as number) < 1 || (raw.minutes as number) > 120) throw new MalformedMessage("minutes is not an integer in 1..120");
    if (raw.purpose !== undefined && raw.purpose !== "LEARN" && raw.purpose !== "AUTHOR") throw new MalformedMessage("purpose is not LEARN or AUTHOR");
    const idle = raw.idleMinutes;
    if (idle !== undefined && (!Number.isInteger(idle) || (idle as number) < 1 || (idle as number) > 60)) throw new MalformedMessage("idleMinutes is not an integer in 1..60");
  }
  return raw as unknown as SessionRequest;
}

/** A lab's work directory: under /home/learner, else the catalog's default. */
export function workDirOf(bundle: EnvironmentBundle, fallback: string): string {
  const dir = bundle.environment.workDir;
  return typeof dir === "string" && (dir === FS_ROOT || dir.startsWith(`${FS_ROOT}/`)) && !dir.includes("..") ? dir.replace(/\/+$/, "") : fallback;
}

const sanitize = (id: string) => id.replace(/[^a-zA-Z0-9_.-]/g, "-").slice(0, 64);

/** What a machine is created with, from the catalog's size and the lab's image; `labels` tell sweeps and a restarted runner what it is. */
export function machineSpec(image: string, bundle: EnvironmentBundle, catalog: EnvCatalog, config: Config, name: string, labels: Record<string, string>, plan?: MachinePlan): MachineSpec {
  const workDir = workDirOf(bundle, catalog.machine.workDir);
  return {
    image,
    name,
    hostname: `lab-${name.replace(/^cinx-lab-/, "").replace(/[^a-z0-9]/gi, "").toLowerCase().slice(0, 8) || "x"}`,
    workDir,
    containerRuntime: config.docker.containerRuntime,
    cpus: catalog.machine.cpus,
    memoryMb: catalog.machine.memoryMb,
    diskMb: catalog.machine.diskMb,
    pidsLimit: catalog.machine.pidsLimit,
    labels,
    env: MACHINE_ENV,
    // a STANDARD machine keeps only its services' capabilities and can never gain privileges; a ROOT one keeps the sudo set
    ...(plan ? { caps: plan.caps, noNewPrivileges: plan.noNewPrivileges } : {}),
  };
}

/** The sudo rule of a ROOT machine, written when it starts: no image carries it, so a STANDARD machine has none to find. */
export const SUDOERS_RULE = [
  "learner ALL=(ALL) NOPASSWD:ALL",
  'Defaults env_keep += "http_proxy https_proxy no_proxy HTTP_PROXY HTTPS_PROXY NO_PROXY"',
];

export interface SessionDeps {
  lab: LabDocker;
  /** Builds and caches recipe images; the default builds them on `lab`. */
  recipes?: RecipeBuilder;
  catalog: EnvCatalog;
  config: Config;
  bundle: (releaseId: string, contentHash: string) => Promise<Bundle>;
  publish: (update: SessionUpdate) => Promise<void>;
  log: (message: string) => void;
  now?: () => number;
}

interface Live {
  id: string;
  machine: Machine | null;
  workDir: string;
  profile: MachineProfile;
  purpose: "LEARN" | "AUTHOR";
  previewPorts: number[];
  startedMs: number;
  expiresMs: number;
  idleMs: number;
  lastActivityMs: number;
  sockets: number;
  state: "starting" | "ready" | "ending";
  ready: Promise<void>;
  expiryTimer: NodeJS.Timeout | null;
  idleTimer: NodeJS.Timeout | null;
}

/** What the socket and preview need of a ready session. */
export interface SessionView {
  machine: Machine;
  workDir: string;
  /** Who the machine's scripts run as: a ROOT machine's as root, a STANDARD one's never. */
  profile: MachineProfile;
  /** AUTHOR is an instructor's test machine, the only one that accepts `exec` frames. */
  purpose: "LEARN" | "AUTHOR";
  /** The ports a preview ticket may name; the first is the one an older ticket without a port means. */
  previewPorts: number[];
  expiresAt: string;
}

const READY_FILE = "/run/cinx-lab-ready";
const BOOTED_FILE = "/run/lab-booted";
const RECENT_ENDED = 200;

export class SessionService {
  private readonly live = new Map<string, Live>();
  private readonly recentlyEnded = new Map<string, { reason: EndReason; expiresAt: string | null }>();
  private readonly endListeners: ((id: string, reason: EndReason) => void)[] = [];
  private readonly validations: Semaphore;
  private infra: Promise<void> | null = null;
  /** Recipe images: `gc()` is called by the start-up sweep. */
  readonly recipes: RecipeBuilder;

  constructor(private readonly deps: SessionDeps) {
    this.validations = new Semaphore(deps.config.lab.maxValidations);
    this.recipes = deps.recipes ?? new RecipeImages(deps.lab, deps.catalog, deps.config, deps.log);
  }

  /** Picks the machine's profile and image: the refusals first, then (STANDARD, or ROOT with a recipe) the cached recipe image. */
  private async prepareImage(bundle: EnvironmentBundle, workDir: string, onBuild?: () => void): Promise<{ plan: MachinePlan; image: string }> {
    const plan = planMachine(bundle, this.deps.catalog, this.deps.config);
    if (plan.warning) this.deps.log(plan.warning);
    if (!(await this.deps.lab.hasImage(plan.image.image))) throw new MachineSetupError(`image ${plan.image.image} is missing: run images/build.sh env`);
    await this.ensureInfra();
    return { plan, image: plan.useRecipeImage ? await this.recipes.ensure(plan, workDir, onBuild) : plan.image.image };
  }

  /** ROOT only: the sudo rule, as root, once the machine is up. */
  private async grantSudo(machine: Machine) {
    const res = await machine.exec({ cmd: ["bash", "-c", 'printf "%s\\n" "$@" > /etc/sudoers.d/learner && chmod 0440 /etc/sudoers.d/learner', "bash", ...SUDOERS_RULE], user: "root", timeoutMs: 10_000, stdoutLimit: 256, stderrLimit: 512 });
    if (res.exitCode !== 0) throw new Error(`the sudo rule could not be written: ${res.stderr.trim()}`);
  }

  private now() {
    return (this.deps.now ?? Date.now)();
  }

  private iso(ms: number) {
    return new Date(ms).toISOString();
  }

  /** The egress proxy, ensured once; a failure is retried at the next call. */
  ensureInfra(): Promise<void> {
    this.infra ??= this.deps.lab.ensureInfra().catch((err) => {
      this.infra = null;
      throw err;
    });
    return this.infra;
  }

  private async emit(update: Omit<SessionUpdate, "occurredAt">, strict = true) {
    try {
      await this.deps.publish({ ...update, occurredAt: this.iso(this.now()) });
    } catch (err) {
      this.deps.log(`publishing ${update.status} of session ${update.sessionId} failed: ${(err as Error)?.message ?? err}`);
      if (strict) throw err;
    }
  }

  /** Handles one request. Throws only when the final update could not be published, so the delivery is retried. */
  async handle(req: SessionRequest): Promise<void> {
    if (req.action === "STOP") return this.stop(req.sessionId);
    return this.start(req);
  }

  private async start(req: SessionRequest): Promise<void> {
    const existing = this.live.get(req.sessionId);
    if (existing) {
      // a redelivered START: no second machine; say where this one stands
      await existing.ready.catch(() => undefined);
      if (existing.state === "ready") await this.emit({ sessionId: existing.id, status: "READY", startedAt: this.iso(existing.startedMs), expiresAt: this.iso(existing.expiresMs) });
      return;
    }
    if (this.live.size >= this.deps.config.lab.maxSessions) {
      this.deps.log(`session ${req.sessionId} refused: ${this.live.size} machines already run (RUNNER_MAX_SESSIONS)`);
      failures.inc({ reason: "session_limit" });
      return this.emit({ sessionId: req.sessionId, status: "FAILED", endReason: "FAILED", detail: "The runner is at its session limit." });
    }
    const entry: Live = {
      id: req.sessionId,
      machine: null,
      workDir: this.deps.catalog.machine.workDir,
      profile: "STANDARD",
      purpose: req.purpose ?? "LEARN",
      previewPorts: [],
      startedMs: this.now(),
      expiresMs: 0,
      idleMs: 0,
      lastActivityMs: this.now(),
      sockets: 0,
      state: "starting",
      ready: Promise.resolve(),
      expiryTimer: null,
      idleTimer: null,
    };
    this.live.set(req.sessionId, entry);
    entry.ready = this.boot(entry, req);
    await entry.ready;
  }

  /** Create, boot, set up, report READY. Any failure removes the machine and reports FAILED with the reason for the instructor. */
  private async boot(entry: Live, req: SessionRequest): Promise<void> {
    const { catalog, config } = this.deps;
    const deps = this.deps;
    let failure: string | null = null;
    const mark = performance.now();
    try {
      const bundle = await deps.bundle(req.releaseId!, req.contentHash!);
      if (bundle.kind !== "ENVIRONMENT") throw new Error(`release ${req.releaseId} is not an ENVIRONMENT release`);
      const { plan, image } = await this.prepareImage(bundle, workDirOf(bundle, catalog.machine.workDir), () => void this.emit({ sessionId: entry.id, status: "STARTING", stage: "PULLING" }, false));
      const purpose = req.purpose ?? "LEARN";
      const idleMinutes = req.idleMinutes ?? (purpose === "AUTHOR" ? catalog.session.authorIdleMinutes : catalog.session.idleMinutes);
      const minutes = req.minutes!;
      const upperBoundMs = this.now() + minutes * 60_000 + catalog.scripts.setupTimeoutSec * 1000;
      const name = `cinx-lab-${sanitize(entry.id)}`;
      await this.emit({ sessionId: entry.id, status: "STARTING", stage: "BOOTING" }, false);
      const spec = machineSpec(
        image,
        bundle,
        catalog,
        config,
        name,
        {
          "cinx.runner": "1",
          [LABELS.session]: entry.id,
          [LABELS.expires]: this.iso(upperBoundMs),
          [LABELS.idle]: String(idleMinutes),
          [LABELS.workDir]: workDirOf(bundle, catalog.machine.workDir),
          [LABELS.preview]: portsOf(bundle).join(","),
          [LABELS.purpose]: purpose,
          [LABELS.profile]: plan.profile,
        },
        plan,
      );
      entry.machine = await deps.lab.createMachine(spec);
      entry.workDir = spec.workDir;
      entry.profile = plan.profile;
      entry.previewPorts = portsOf(bundle);
      entry.idleMs = idleMinutes * 60_000;
      await this.waitBooted(entry.machine, spec.workDir, plan.profile === "ROOT" && !plan.useRecipeImage);
      await this.emit({ sessionId: entry.id, status: "STARTING", stage: "SETUP" }, false);
      if (plan.profile === "ROOT") {
        await this.grantSudo(entry.machine);
        if (bundle.environment.setupScript.trim()) {
          const setup = await runScript(entry.machine, bundle.environment.setupScript, { timeoutSec: catalog.scripts.setupTimeoutSec, tailBytes: 2048, cwd: spec.workDir });
          if (!setup.ok) throw new Error(setup.timedOut ? `The setup script timed out.\n${setup.output}` : `The setup script failed (exit ${setup.exitCode}).\n${setup.output}`);
        }
      }
      entry.expiresMs = this.now() + minutes * 60_000;
      entry.lastActivityMs = this.now();
      await entry.machine.exec({ cmd: ["bash", "-c", 'printf %s "$1" > ' + READY_FILE, "bash", this.iso(entry.expiresMs)], user: "root", timeoutMs: 10_000, stdoutLimit: 256, stderrLimit: 256 });
    } catch (err) {
      failure = String((err as Error)?.message ?? err).trim() || "unknown error";
    }
    if (failure !== null) {
      deps.log(`session ${entry.id} failed to start: ${failure.slice(0, 300)}`);
      sessionStartSeconds.observe({ result: "failed" }, since(mark));
      failures.inc({ reason: "session_boot" });
      await entry.machine?.remove().catch(() => undefined);
      this.live.delete(entry.id);
      entry.state = "ending";
      await this.emit({ sessionId: entry.id, status: "FAILED", endReason: "FAILED", detail: failure.slice(-2048) });
      return;
    }
    entry.state = "ready";
    sessionStartSeconds.observe({ result: "ready" }, since(mark));
    this.armTimers(entry);
    await this.emit({ sessionId: entry.id, status: "READY", startedAt: this.iso(entry.startedMs), expiresAt: this.iso(entry.expiresMs) });
  }

  /** The image's entrypoint touches a marker once its daemons are up; the work directory must exist and be the learner's before setup. */
  private async waitBooted(machine: Machine, workDir: string, chownWorkDir: boolean) {
    const deadline = this.now() + 60_000;
    for (;;) {
      const res = await machine.exec({ cmd: ["test", "-f", BOOTED_FILE], user: "root", timeoutMs: 5000, stdoutLimit: 64, stderrLimit: 64 });
      if (res.exitCode === 0) break;
      if (this.now() > deadline) throw new Error("The machine did not finish booting in 60 seconds.");
      await new Promise((r) => setTimeout(r, 500));
    }
    // a recipe image already has the work dir, the learner's; a STANDARD machine keeps no CHOWN to make it again
    if (chownWorkDir) await machine.exec({ cmd: ["bash", "-c", 'mkdir -p "$1" && chown learner:learner "$1"', "bash", workDir], user: "root", timeoutMs: 10_000, stdoutLimit: 256, stderrLimit: 256 });
  }

  private armTimers(entry: Live) {
    entry.expiryTimer = setTimeout(() => void this.end(entry, "EXPIRED"), Math.max(0, entry.expiresMs - this.now()));
    entry.expiryTimer.unref?.();
    this.scheduleIdle(entry, entry.idleMs);
  }

  private scheduleIdle(entry: Live, delayMs: number) {
    if (entry.idleTimer) clearTimeout(entry.idleTimer);
    entry.idleTimer = setTimeout(() => {
      if (entry.state !== "ready") return;
      const idleFor = this.now() - entry.lastActivityMs;
      // an open socket is activity; the clock restarts when the last one closes
      if (entry.sockets > 0) return this.scheduleIdle(entry, entry.idleMs);
      if (idleFor >= entry.idleMs) return void this.end(entry, "IDLE");
      this.scheduleIdle(entry, entry.idleMs - idleFor);
    }, delayMs);
    entry.idleTimer.unref?.();
  }

  private async stop(id: string) {
    const entry = this.live.get(id);
    if (!entry) {
      // already gone (expired, idle, never started): tell learning anyway, it applies only what moves the session forward
      return this.emit({ sessionId: id, status: "ENDED", endReason: "STOPPED" });
    }
    await entry.ready.catch(() => undefined);
    if (this.live.get(id) === entry) await this.end(entry, "STOPPED");
  }

  /** Removes the machine and reports ENDED. Safe to call twice. */
  private async end(entry: Live, reason: EndReason) {
    if (entry.state === "ending") return;
    entry.state = "ending";
    if (entry.expiryTimer) clearTimeout(entry.expiryTimer);
    if (entry.idleTimer) clearTimeout(entry.idleTimer);
    this.live.delete(entry.id);
    this.recentlyEnded.set(entry.id, { reason, expiresAt: entry.expiresMs ? this.iso(entry.expiresMs) : null });
    if (this.recentlyEnded.size > RECENT_ENDED) this.recentlyEnded.delete(this.recentlyEnded.keys().next().value!);
    for (const listener of this.endListeners) listener(entry.id, reason);
    await entry.machine?.remove().catch((err) => this.deps.log(`removing the machine of session ${entry.id} failed: ${err?.message ?? err}`));
    this.deps.log(`session ${entry.id} ended (${reason})`);
    await this.emit({ sessionId: entry.id, status: "ENDED", endReason: reason, startedAt: this.iso(entry.startedMs) }, false);
  }

  /** Machines held now, by state and purpose, for the `cinx_lab_sessions` gauge. */
  counts(): { state: Live["state"]; purpose: Live["purpose"]; n: number }[] {
    const out = new Map<string, { state: Live["state"]; purpose: Live["purpose"]; n: number }>();
    for (const entry of this.live.values()) {
      const key = `${entry.state}/${entry.purpose}`;
      const row = out.get(key) ?? { state: entry.state, purpose: entry.purpose, n: 0 };
      row.n += 1;
      out.set(key, row);
    }
    return [...out.values()];
  }

  /** The session if it is READY. */
  view(id: string): SessionView | null {
    const e = this.live.get(id);
    if (!e || e.state !== "ready" || !e.machine) return null;
    return { machine: e.machine, workDir: e.workDir, profile: e.profile, purpose: e.purpose, previewPorts: e.previewPorts, expiresAt: this.iso(e.expiresMs) };
  }

  /** Why a session that is gone ended, while the runner still remembers. */
  endedReason(id: string) {
    return this.recentlyEnded.get(id) ?? null;
  }

  /** The machine of a session for a submit; a session still starting is waited for. Null when there is none. */
  async machineOf(id: string): Promise<Machine | null> {
    const e = this.live.get(id);
    if (!e) return null;
    await e.ready.catch(() => undefined);
    return e.state === "ready" ? e.machine : null;
  }

  onEnded(cb: (id: string, reason: EndReason) => void) {
    this.endListeners.push(cb);
  }

  /** A keystroke, a file write or a ping. */
  touch(id: string) {
    const e = this.live.get(id);
    if (e) e.lastActivityMs = this.now();
  }

  socketOpened(id: string) {
    const e = this.live.get(id);
    if (e) {
      e.sockets++;
      e.lastActivityMs = this.now();
    }
  }

  socketClosed(id: string) {
    const e = this.live.get(id);
    if (e) {
      e.sockets = Math.max(0, e.sockets - 1);
      e.lastActivityMs = this.now();
    }
  }

  get size() {
    return this.live.size;
  }

  /**
   * A throwaway machine for the instructor's check: the lab's own image, size and setup spec, not counted in the session
   * cap but bounded by `RUNNER_MAX_VALIDATIONS`, always removed. `fn` runs when the machine has booted; setup is `fn`'s job.
   */
  async withThrowaway<T>(attemptId: string, bundle: EnvironmentBundle, fn: (machine: Machine, workDir: string, profile: MachineProfile) => Promise<T>): Promise<T> {
    return this.validations.run(async () => {
      const workDir = workDirOf(bundle, this.deps.catalog.machine.workDir);
      const { plan, image } = await this.prepareImage(bundle, workDir);
      const name = `cinx-lab-check-${sanitize(attemptId)}-${randomUUID().slice(0, 6)}`;
      const spec = machineSpec(image, bundle, this.deps.catalog, this.deps.config, name, { "cinx.runner": "1", [LABELS.validation]: attemptId, [LABELS.profile]: plan.profile }, plan);
      const machine = await this.deps.lab.createMachine(spec);
      try {
        await this.waitBooted(machine, spec.workDir, plan.profile === "ROOT" && !plan.useRecipeImage);
        if (plan.profile === "ROOT") await this.grantSudo(machine);
        return await fn(machine, spec.workDir, plan.profile);
      } finally {
        await machine.remove().catch(() => undefined);
      }
    });
  }

  /**
   * Start-up: removes throwaway machines, rebuilds the sessions that still have a ready machine (timers from the ready
   * marker, else the label) and removes the rest. Returns the ENDED updates to publish once the broker is connected.
   */
  async recover(): Promise<SessionUpdate[]> {
    const updates: SessionUpdate[] = [];
    let machines: MachineInfo[];
    try {
      machines = await this.deps.lab.list();
    } catch (err) {
      this.deps.log(`session recovery skipped, docker is not reachable: ${(err as Error)?.message ?? err}`);
      return updates;
    }
    for (const info of machines) {
      const machine = this.deps.lab.attach(info.id);
      const id = info.labels[LABELS.session];
      if (!id) {
        await machine.remove().catch(() => undefined);
        continue;
      }
      if (info.legacyNetwork) {
        // made before each machine had its own network: it shares one with the others, so it does not stay
        await machine.remove().catch(() => undefined);
        updates.push({ sessionId: id, status: "ENDED", endReason: "FAILED", startedAt: this.iso(info.createdMs), occurredAt: this.iso(this.now()) });
        continue;
      }
      const marker = info.running ? await machine.exec({ cmd: ["cat", READY_FILE], user: "root", timeoutMs: 5000, stdoutLimit: 128, stderrLimit: 64 }).catch(() => null) : null;
      if (!marker || marker.exitCode !== 0) {
        // never became ready: its START is redelivered and builds a fresh one
        await machine.remove().catch(() => undefined);
        continue;
      }
      const expiresMs = Date.parse(marker.stdout.trim()) || Date.parse(info.labels[LABELS.expires] ?? "");
      if (!Number.isFinite(expiresMs) || expiresMs <= this.now()) {
        await machine.remove().catch(() => undefined);
        updates.push({ sessionId: id, status: "ENDED", endReason: "EXPIRED", startedAt: this.iso(info.createdMs), occurredAt: this.iso(this.now()) });
        continue;
      }
      const idleMinutes = Number(info.labels[LABELS.idle]) || this.deps.catalog.session.idleMinutes;
      const entry: Live = {
        id,
        machine,
        workDir: info.labels[LABELS.workDir] || this.deps.catalog.machine.workDir,
        // a machine without the profile label predates the profiles: it was made with sudo, so ROOT
        profile: info.labels[LABELS.profile] === "STANDARD" ? "STANDARD" : "ROOT",
        // a machine without the label predates it: treat it as a learner's
        purpose: info.labels[LABELS.purpose] === "AUTHOR" ? "AUTHOR" : "LEARN",
        previewPorts: (info.labels[LABELS.preview] ?? "").split(",").map(Number).filter((p) => Number.isInteger(p) && p > 0),
        startedMs: info.createdMs,
        expiresMs,
        idleMs: idleMinutes * 60_000,
        lastActivityMs: this.now(),
        sockets: 0,
        state: "ready",
        ready: Promise.resolve(),
        expiryTimer: null,
        idleTimer: null,
      };
      this.live.set(id, entry);
      this.armTimers(entry);
      this.deps.log(`recovered session ${id}, ends ${this.iso(expiresMs)}`);
    }
    await this.deps.lab.sweepNetworks().then(
      (n) => n && this.deps.log(`removed ${n} orphan machine network(s)`),
      (err) => this.deps.log(`machine network sweep failed: ${(err as Error)?.message ?? err}`),
    );
    return updates;
  }

  /** Stops the timers; the machines keep running and the next start-up recovers them. */
  shutdown() {
    for (const e of this.live.values()) {
      if (e.expiryTimer) clearTimeout(e.expiryTimer);
      if (e.idleTimer) clearTimeout(e.idleTimer);
    }
  }
}

/**
 * One delivery of the session queue's request key. Malformed: nacked without requeue (dead-letter queue). A failure to
 * publish the final update requeues the delivery after a pause; the START that comes back finds the machine and re-reports it.
 */
export async function processSessionDelivery(
  content: Buffer,
  io: DeliveryIo,
  deps: { service: Pick<SessionService, "handle">; log: (message: string) => void; sleep?: (ms: number) => Promise<void> },
): Promise<"acked" | "rejected" | "requeued"> {
  let req: SessionRequest;
  try {
    req = parseSessionRequest(content);
  } catch (err) {
    deps.log(`dropping a malformed session message: ${err instanceof MalformedMessage ? err.message : String(err)}`);
    io.nack(false);
    return "rejected";
  }
  try {
    await deps.service.handle(req);
    io.ack();
    return "acked";
  } catch (err) {
    deps.log(`session ${req.sessionId} ${req.action} could not complete: ${(err as Error)?.message ?? err}`);
    await (deps.sleep ?? ((ms: number) => new Promise<void>((r) => setTimeout(r, ms))))(5000);
    io.nack(true);
    return "requeued";
  }
}

/** The release's preview ports; a bundle from before phase E names one `previewPort`. */
export function portsOf(bundle: { environment: { previewPorts?: number[]; previewPort?: number | null } }): number[] {
  const ports = bundle.environment.previewPorts?.length ? bundle.environment.previewPorts : bundle.environment.previewPort ? [bundle.environment.previewPort] : [];
  return ports.filter((p) => Number.isInteger(p) && p > 0 && p <= 65535);
}
