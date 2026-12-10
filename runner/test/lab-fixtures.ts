import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parseEnvironments } from "../src/envcatalog.ts";
import type { LabDocker, Machine, MachineExecRequest, MachineExecResult, MachineInfo, MachineSpec, RecipeImageInfo, Terminal } from "../src/labmachine.ts";
import type { SessionUpdate } from "../src/session.ts";
import type { EnvironmentBundle, LabRunRequested } from "../src/types.ts";
import { repoRoot, testConfig } from "./fixtures.ts";

export const envCatalog = parseEnvironments(readFileSync(resolve(repoRoot, "contracts/labs/cinx-lab-environments.yaml"), "utf8"));

export const envBundle: EnvironmentBundle = {
  releaseId: "rel-1",
  lessonId: "les-1",
  contentHash: "hash-1",
  kind: "ENVIRONMENT",
  environment: { imageId: "ubuntu-base", profile: "ROOT", setupScript: "echo setting-up", workDir: "/home/learner/lab", previewPort: 8080 },
  steps: [
    { id: "s1", checkScript: "test -f /tmp/a || { echo 'file a is missing'; exit 1; }", solveScript: "touch /tmp/a" },
    { id: "s2", checkScript: "test -f /tmp/b", solveScript: "touch /tmp/b" },
  ],
};

export const envJob: LabRunRequested = {
  attemptId: "att-1",
  lessonId: "les-1",
  kind: "ENVIRONMENT",
  sessionId: "sess-1",
  releaseId: "rel-1",
  contentHash: "hash-1",
  purpose: "SUBMIT",
  runtimeId: "ubuntu-base",
  source: "",
  caseIds: [],
  limits: { timeLimitMs: 120_000, memoryLimitMb: 1024, outputLimitBytes: 4096 },
};

/** The script a runScript or runCheck exec carries, whichever wrapper it went through. */
export function scriptOf(req: MachineExecRequest): string | null {
  if (req.cmd[0] === "bash" && req.cmd[1] === "-c" && req.cmd[2].startsWith("set -o pipefail")) return req.cmd[5];
  if (req.cmd[0] === "timeout" && req.cmd[4] === "bash") return req.cmd[6];
  return null;
}

export type Handler = (req: MachineExecRequest, machine: FakeMachine) => Partial<MachineExecResult> | undefined;

export class FakeTerminal implements Terminal {
  written: string[] = [];
  size: [number, number] | null = null;
  closed = false;
  private data: ((c: Buffer) => void)[] = [];
  private close_: (() => void)[] = [];
  write(d: string) {
    this.written.push(d);
  }
  resize(cols: number, rows: number) {
    this.size = [cols, rows];
  }
  onData(cb: (c: Buffer) => void) {
    this.data.push(cb);
  }
  onClose(cb: () => void) {
    this.close_.push(cb);
  }
  close() {
    this.closed = true;
  }
  emit(text: string) {
    for (const cb of this.data) cb(Buffer.from(text));
  }
  exit() {
    for (const cb of this.close_) cb();
  }
}

export class FakeMachine implements Machine {
  execs: MachineExecRequest[] = [];
  removed = false;
  files = new Set<string>();
  terminals: FakeTerminal[] = [];
  ip: string | null = "172.30.0.5";
  constructor(
    readonly id: string,
    public handler: Handler = () => undefined,
  ) {}
  async exec(req: MachineExecRequest): Promise<MachineExecResult> {
    this.execs.push(req);
    const custom = this.handler(req, this);
    const res = { exitCode: 0, stdout: "", stderr: "", timedOut: false, elapsedMs: 3, ...custom };
    // a streaming caller hears the output as chunks, like the Docker machine's
    if (req.onData && res.stdout) req.onData(Buffer.from(res.stdout), "stdout");
    if (req.onData && res.stderr) req.onData(Buffer.from(res.stderr), "stderr");
    return res;
  }
  archives: { dir: string; tar: Buffer }[] = [];
  async putArchive(dir: string, tar: Buffer) {
    this.archives.push({ dir, tar });
  }
  async openTerminal() {
    const t = new FakeTerminal();
    this.terminals.push(t);
    return t;
  }
  async address() {
    return this.ip;
  }
  async remove() {
    this.removed = true;
  }
}

/** Machines that touch and test files by the scripts' own words, so a check fails until its solve script ran. */
export const fileHandler: Handler = (req, m) => {
  const script = scriptOf(req);
  if (script === null) return undefined;
  const touch = /^touch (\S+)$/.exec(script);
  if (touch) {
    m.files.add(touch[1]);
    return undefined;
  }
  const test = /test -f (\S+)/.exec(script);
  if (test) return m.files.has(test[1]) ? { stdout: "" } : { exitCode: 1, stdout: script.includes("echo '") ? "file a is missing\n" : "" };
  return undefined;
};

export class FakeLab implements LabDocker {
  machines: FakeMachine[] = [];
  specs: MachineSpec[] = [];
  infraCalls = 0;
  images = new Set(["cinx-lab-env-ubuntu-base:1"]);
  listed: MachineInfo[] = [];
  attached = new Map<string, FakeMachine>();
  sweeps = 0;
  sweepError: Error | null = null;
  createError: Error | null = null;
  constructor(public handler: Handler = fileHandler) {}
  async ensureInfra() {
    this.infraCalls++;
  }
  async hasImage(name: string) {
    return this.images.has(name);
  }
  async imageId(name: string) {
    return this.images.has(name) ? `sha256:${name}` : null;
  }
  commits: { ref: string; changes: string[] }[] = [];
  used = new Map<string, number>();
  recipeImages: RecipeImageInfo[] = [];
  removedImages: string[] = [];
  async commit(_machine: Machine, ref: string, changes: string[]) {
    this.commits.push({ ref, changes });
    this.images.add(ref);
  }
  async markImageUsed(ref: string, day: number) {
    this.used.set(ref, day);
  }
  async listRecipeImages() {
    return this.recipeImages;
  }
  async removeImage(id: string) {
    this.removedImages.push(id);
  }
  async createMachine(spec: MachineSpec) {
    if (this.createError) throw this.createError;
    this.specs.push(spec);
    const m = new FakeMachine(`m${this.machines.length + 1}`, (req, self) => (req.cmd[0] === "test" && req.cmd[1] === "-f" ? { exitCode: 0 } : this.handler(req, self)));
    this.machines.push(m);
    return m;
  }
  attach(id: string) {
    const m = this.attached.get(id) ?? new FakeMachine(id);
    this.attached.set(id, m);
    return m;
  }
  async list() {
    return this.listed;
  }
  async sweepNetworks() {
    this.sweeps++;
    if (this.sweepError) throw this.sweepError;
    return 0;
  }
}

export const labConfig = testConfig;

export const flush = async () => {
  for (let i = 0; i < 10; i++) await new Promise((r) => setImmediate(r));
};

export function recorder() {
  const updates: SessionUpdate[] = [];
  return { updates, publish: async (u: SessionUpdate) => void updates.push(u), statuses: () => updates.map((u) => `${u.status}${u.stage ? `:${u.stage}` : ""}${u.endReason ? `:${u.endReason}` : ""}`) };
}
