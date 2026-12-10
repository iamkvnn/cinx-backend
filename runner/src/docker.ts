import { Writable } from "node:stream";
import Docker from "dockerode";
import { RUNNER_LABEL, SANDBOX_UID, WORK_DIR, type ContainerSpec, type DockerClient, type ExecRequest, type ExecResult, type SandboxContainer } from "./sandbox.js";

/** The Docker API options for a sandbox container: no network, read-only root, a tmpfs work dir, no capabilities, hard limits. */
export function buildCreateOptions(spec: ContainerSpec): Docker.ContainerCreateOptions {
  const memory = spec.memoryMb * 1024 * 1024;
  const tmpfsOwner = `uid=${SANDBOX_UID},gid=${SANDBOX_UID}`;
  return {
    Image: spec.image,
    Entrypoint: ["sleep"],
    Cmd: ["infinity"],
    User: spec.user,
    WorkingDir: WORK_DIR,
    Env: spec.env,
    Labels: spec.labels,
    // not NetworkDisabled: that leaves /etc/hosts empty, and Vite resolves `localhost`; mode none has only the loopback
    AttachStdin: false,
    AttachStdout: false,
    AttachStderr: false,
    HostConfig: {
      NetworkMode: "none",
      ReadonlyRootfs: true,
      Tmpfs: {
        [WORK_DIR]: `rw,exec,nosuid,nodev,size=${spec.workSizeMb}m,mode=0755,${tmpfsOwner}`,
        "/tmp": `rw,noexec,nosuid,nodev,size=${spec.tmpSizeMb ?? 64}m,mode=1777,${tmpfsOwner}`,
      },
      CapDrop: ["ALL"],
      ...(spec.capAdd?.length ? { CapAdd: spec.capAdd } : {}),
      SecurityOpt: ["no-new-privileges"],
      Privileged: false,
      Memory: memory,
      MemorySwap: memory,
      PidsLimit: spec.pidsLimit,
      NanoCpus: Math.round(spec.cpus * 1e9),
      Runtime: spec.containerRuntime,
      // sleep is pid 1: the kernel ignores a SIGKILL sent to it from inside, so `kill -9 -1` after a timeout cannot stop the container
      Init: false,
      AutoRemove: false,
      Ulimits: [
        { Name: "nofile", Soft: 1024, Hard: 1024 },
        { Name: "core", Soft: 0, Hard: 0 },
      ],
    },
  };
}

/** Keeps the first `limit` bytes; calls `onExceed` once when more than `killAt` bytes arrive. The rest is dropped. */
export function collector(limit: number, killAt: number, onExceed: () => void) {
  const chunks: Buffer[] = [];
  let kept = 0;
  let seen = 0;
  let exceeded = false;
  const stream = new Writable({
    write(chunk: Buffer, _enc, cb) {
      seen += chunk.length;
      if (kept < limit) {
        const take = chunk.subarray(0, limit - kept);
        chunks.push(take);
        kept += take.length;
      }
      if (seen > killAt && !exceeded) {
        exceeded = true;
        onExceed();
      }
      cb();
    },
  });
  return { stream, text: () => Buffer.concat(chunks).toString("utf8"), exceeded: () => exceeded };
}

/** A program that writes this much to stderr is stopped as if it had flooded stdout. */
const STDERR_KILL_AT = 1024 * 1024;

class DockerodeContainer implements SandboxContainer {
  constructor(
    private readonly docker: Docker,
    private readonly container: Docker.Container,
  ) {}

  async exec(req: ExecRequest): Promise<ExecResult> {
    return this.execInternal(req, true);
  }

  private async execInternal(req: ExecRequest, allowKill: boolean): Promise<ExecResult> {
    const exec = await this.container.exec({
      Cmd: req.cmd,
      ...(req.user ? { User: req.user } : {}),
      AttachStdin: true,
      AttachStdout: true,
      AttachStderr: true,
      Tty: false,
    });
    let killed = false;
    const killAll = () => {
      if (!allowKill || killed) return;
      killed = true;
      // the exec API has no kill; every process of the sandbox user except pid 1 goes
      void this.execInternal({ cmd: ["sh", "-c", "kill -9 -1"], timeoutMs: 5000, stdoutLimit: 1024, stderrLimit: 1024 }, false).catch(() => undefined);
    };
    const out = collector(req.stdoutLimit, req.stdoutLimit, killAll);
    const err = collector(req.stderrLimit, STDERR_KILL_AT, killAll);
    const started = performance.now();
    const stream = await exec.start({ hijack: true, stdin: true });
    this.docker.modem.demuxStream(stream, out.stream, err.stream);
    let timedOut = false;
    const finished = new Promise<void>((resolve) => {
      stream.on("end", resolve);
      stream.on("close", resolve);
      stream.on("error", resolve);
    });
    const timer = setTimeout(() => {
      timedOut = true;
      killAll();
    }, req.timeoutMs);
    const hardStop = new Promise<void>((resolve) => setTimeout(resolve, req.timeoutMs + 5000).unref());
    stream.on("error", () => undefined);
    const input = req.stdinBytes ?? req.stdin;
    if (input) stream.write(input);
    stream.end();
    await Promise.race([finished, hardStop]);
    clearTimeout(timer);
    const elapsedMs = Math.round(performance.now() - started);
    stream.destroy();
    let exitCode: number | null = null;
    try {
      const info = await exec.inspect();
      exitCode = info.Running ? null : info.ExitCode;
    } catch {
      exitCode = null;
    }
    return {
      exitCode,
      stdout: out.text(),
      stderr: err.text(),
      timedOut,
      stdoutExceeded: out.exceeded(),
      stderrExceeded: err.exceeded(),
      elapsedMs,
    };
  }

  async peakMemoryKb() {
    const res = await this.execInternal(
      {
        cmd: ["sh", "-c", "cat /sys/fs/cgroup/memory.peak 2>/dev/null || cat /sys/fs/cgroup/memory/memory.max_usage_in_bytes 2>/dev/null || echo 0"],
        timeoutMs: 5000,
        stdoutLimit: 64,
        stderrLimit: 64,
      },
      false,
    );
    const bytes = Number(res.stdout.trim());
    return Number.isFinite(bytes) ? Math.round(bytes / 1024) : 0;
  }

  async remove() {
    await this.container.remove({ force: true, v: true });
  }
}

export class DockerodeClient implements DockerClient {
  constructor(private readonly docker: Docker) {}

  static fromSocket(socketPath: string) {
    return new DockerodeClient(new Docker({ socketPath }));
  }

  async createContainer(spec: ContainerSpec): Promise<SandboxContainer> {
    const container = await this.docker.createContainer(buildCreateOptions(spec));
    try {
      await container.start();
    } catch (err) {
      await container.remove({ force: true }).catch(() => undefined);
      throw err;
    }
    return new DockerodeContainer(this.docker, container);
  }

  async ping() {
    await this.docker.ping();
  }

  async hasImage(name: string) {
    try {
      await this.docker.getImage(name).inspect();
      return true;
    } catch {
      return false;
    }
  }

  async sweepStale(maxAgeMs: number) {
    const list = await this.docker.listContainers({ all: true, filters: { label: [`${RUNNER_LABEL}=1`] } });
    const cutoff = Date.now() - maxAgeMs;
    // a lab machine is ended by its session's timers, a recipe build by its builder, never by this sweep
    const stale = list.filter((c) => c.Created * 1000 < cutoff && !c.Labels?.["cinx.runner.session"] && !c.Labels?.["cinx.runner.validation"] && !c.Names?.some((n) => n.startsWith("/cinx-lab-build-")));
    await Promise.all(stale.map((c) => this.docker.getContainer(c.Id).remove({ force: true, v: true }).catch(() => undefined)));
    return stale.length;
  }
}
