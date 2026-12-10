import type { Config } from "./config.js";
import type { Runtime } from "./runtimes.js";
import type { Stack } from "./stacks.js";

/** The label every container the runner creates carries; sweeps and cleanups touch only containers that have it. */
export const RUNNER_LABEL = "cinx.runner";
export const SANDBOX_UID = 10001;

/** What one container of an attempt is created with. The Docker adapter turns it into API options (`docker.ts`). */
export interface ContainerSpec {
  image: string;
  user: string;
  containerRuntime: string;
  memoryMb: number;
  pidsLimit: number;
  cpus: number;
  workSizeMb: number;
  /** Size of /tmp; the default is 64. */
  tmpSizeMb?: number;
  /** Capabilities kept after dropping all: only a project's root execs use them, the learner's processes get none. */
  capAdd?: string[];
  env: string[];
  labels: Record<string, string>;
}

export interface ExecRequest {
  cmd: string[];
  /** The exec's user; the container's own (10001) when absent. */
  user?: string;
  stdin?: string;
  /** Binary input (a tar archive); wins over `stdin`. */
  stdinBytes?: Buffer;
  timeoutMs: number;
  stdoutLimit: number;
  stderrLimit: number;
}

export interface ExecResult {
  exitCode: number | null;
  stdout: string;
  stderr: string;
  timedOut: boolean;
  stdoutExceeded: boolean;
  stderrExceeded: boolean;
  elapsedMs: number;
}

export interface SandboxContainer {
  exec(req: ExecRequest): Promise<ExecResult>;
  /** Container-wide memory high-water mark in KB, 0 when the cgroup does not say. */
  peakMemoryKb(): Promise<number>;
  remove(): Promise<void>;
}

export interface DockerClient {
  createContainer(spec: ContainerSpec): Promise<SandboxContainer>;
  ping(): Promise<void>;
  hasImage(name: string): Promise<boolean>;
  /** Removes runner containers older than the age; returns how many. */
  sweepStale(maxAgeMs: number): Promise<number>;
}

/** Per-runtime container sizing: a compiler needs more memory than a small lab limit allows. */
const PROFILES: Record<string, { minMemoryMb: number; workSizeMb: number }> = {
  "python-3.12": { minMemoryMb: 64, workSizeMb: 32 },
  "node-22-js": { minMemoryMb: 96, workSizeMb: 32 },
  "node-22-ts": { minMemoryMb: 384, workSizeMb: 32 },
  "java-21": { minMemoryMb: 256, workSizeMb: 32 },
  "cpp-gcc14": { minMemoryMb: 192, workSizeMb: 64 },
  "postgres-16": { minMemoryMb: 256, workSizeMb: 128 },
};

export function containerSpec(runtime: Runtime, memoryLimitMb: number, attemptId: string, config: Config): ContainerSpec {
  const profile = PROFILES[runtime.id] ?? { minMemoryMb: 128, workSizeMb: 64 };
  return {
    image: runtime.image,
    user: `${SANDBOX_UID}:${SANDBOX_UID}`,
    containerRuntime: config.docker.containerRuntime,
    memoryMb: Math.max(memoryLimitMb, profile.minMemoryMb),
    pidsLimit: config.docker.pidsLimit,
    cpus: config.docker.cpus,
    workSizeMb: profile.workSizeMb,
    env: ["HOME=/work", "TMPDIR=/tmp", "LANG=C.UTF-8", "PYTHONIOENCODING=utf-8", "PYTHONDONTWRITEBYTECODE=1"],
    labels: { [RUNNER_LABEL]: "1", "cinx.runner.attempt": attemptId },
  };
}

/** A project container: the stack's image, a 512 MB work dir, and root's file capabilities for laying out the fixed files. */
export function projectContainerSpec(stack: Stack, memoryLimitMb: number, attemptId: string, config: Config): ContainerSpec {
  return {
    image: stack.image,
    user: `${SANDBOX_UID}:${SANDBOX_UID}`,
    containerRuntime: config.docker.containerRuntime,
    memoryMb: Math.max(memoryLimitMb, 256),
    pidsLimit: config.docker.pidsLimit,
    cpus: config.docker.cpus,
    workSizeMb: 512,
    tmpSizeMb: 256,
    capAdd: ["CHOWN", "DAC_OVERRIDE", "FOWNER"],
    env: ["HOME=/tmp", "TMPDIR=/tmp", "LANG=C.UTF-8", "PYTHONIOENCODING=utf-8", "PYTHONDONTWRITEBYTECODE=1", "CI=1"],
    labels: { [RUNNER_LABEL]: "1", "cinx.runner.attempt": attemptId },
  };
}

export const WORK_DIR = "/work";

/**
 * `sh -c "exec <command>"`: the shell expands globs, then is replaced by the command. It first makes itself the OOM
 * killer's preferred victim, so a memory hog dies instead of the container's init.
 */
export const shell = (command: string) => ["sh", "-c", `echo 1000 > /proc/self/oom_score_adj 2>/dev/null; exec ${command}`];

export interface RunResult extends ExecResult {
  /** The attempt's total time ran out before or during this step. */
  attemptExpired: boolean;
}

/** One container for one attempt, with a deadline that no step may pass. */
export class Sandbox {
  private constructor(
    private readonly container: SandboxContainer,
    private readonly deadline: number,
    private readonly now: () => number,
  ) {}

  static async open(
    client: DockerClient,
    runtime: Runtime,
    opts: { memoryLimitMb: number; attemptId: string; config: Config; now?: () => number },
  ) {
    const now = opts.now ?? Date.now;
    const container = await client.createContainer(containerSpec(runtime, opts.memoryLimitMb, opts.attemptId, opts.config));
    return new Sandbox(container, now() + opts.config.attemptTimeoutMs, now);
  }

  /** A project's container; `timeoutMs` is the whole attempt, the layout steps included. */
  static async openProject(
    client: DockerClient,
    stack: Stack,
    opts: { memoryLimitMb: number; attemptId: string; config: Config; timeoutMs: number; now?: () => number },
  ) {
    const now = opts.now ?? Date.now;
    const container = await client.createContainer(projectContainerSpec(stack, opts.memoryLimitMb, opts.attemptId, opts.config));
    return new Sandbox(container, now() + opts.timeoutMs, now);
  }

  /** Runs a command in the container; its time limit is capped by what is left of the attempt. */
  async run(cmd: string[], req: { stdin?: string; stdinBytes?: Buffer; user?: string; timeoutMs: number; stdoutLimit: number; stderrLimit?: number }): Promise<RunResult> {
    const left = this.deadline - this.now();
    if (left <= 0) {
      return { exitCode: null, stdout: "", stderr: "", timedOut: true, stdoutExceeded: false, stderrExceeded: false, elapsedMs: 0, attemptExpired: true };
    }
    const timeoutMs = Math.min(req.timeoutMs, left);
    const result = await this.container.exec({
      cmd,
      user: req.user,
      stdin: req.stdin,
      stdinBytes: req.stdinBytes,
      timeoutMs,
      stdoutLimit: req.stdoutLimit,
      stderrLimit: req.stderrLimit ?? 4096,
    });
    return { ...result, attemptExpired: result.timedOut && timeoutMs < req.timeoutMs };
  }

  /** Writes a file under /work by piping it into `cat`, which works on a read-only root with a tmpfs work dir. */
  async writeFile(name: string, content: string) {
    const res = await this.run(["sh", "-c", 'cat > "$1"', "sh", `${WORK_DIR}/${name}`], { stdin: content, timeoutMs: 10_000, stdoutLimit: 1024 });
    if (res.exitCode !== 0) throw new Error(`could not write ${name}: ${res.stderr.trim() || `exit ${res.exitCode}`}`);
  }

  peakMemoryKb() {
    return this.container.peakMemoryKb().catch(() => 0);
  }

  async close() {
    await this.container.remove().catch(() => undefined);
  }
}
