import { randomInt, randomUUID } from "node:crypto";
import { Writable } from "node:stream";
import Docker from "dockerode";
import type { Config } from "./config.js";
import { collector } from "./docker.js";
import { checkPool, pickSubnet } from "./labnet.js";
import { BUILD_NAME_PREFIX, LABELS, MACHINE_NET_LABEL, RECIPE_REPO, RECIPE_USED_REPO, type LabDocker, type Machine, type MachineExecRequest, type MachineExecResult, type MachineInfo, type MachineSpec, type RecipeImageInfo, type Terminal } from "./labmachine.js";

/** Label on the egress network, the proxy and every machine network: what the runner owns here. */
export const LAB_INFRA_LABEL = "cinx.runner.lab";

/** Name prefix of a machine's own network. */
export const MACHINE_NET_PREFIX = "cinx-labnet-";

/** The shared network of the first design, removed when found. */
const LEGACY_NETWORK = "cinx-lab-net";

const statusOf = (err: unknown) => (err as { statusCode?: number }).statusCode;

/**
 * Capabilities a lab machine keeps after `CapDrop: ALL`. The learner is root in effect (passwordless sudo), so the set is
 * the least that sudo, apt and `service` need, not a defence against root:
 * - CHOWN, DAC_OVERRIDE, FOWNER, FSETID: dpkg and apt unpack packages and set owner, mode and setgid bits on files they do not own;
 * - SETUID, SETGID: sudo and su switch user, apt drops to `_apt`, daemons drop to `www-data` or `postgres`;
 * - KILL: `service stop`, `kill` and `timeout` signal processes of another user;
 * - NET_BIND_SERVICE: nginx, apache and friends listen on ports under 1024;
 * - AUDIT_WRITE: sudo and PAM write an audit record and complain loudly without it;
 * - SYS_CHROOT: some package maintainer scripts chroot.
 * `no-new-privileges` is deliberately off: it would stop sudo's setuid binary from working. Nothing else is added: no NET_RAW,
 * NET_ADMIN, SYS_ADMIN, MKNOD or SETFCAP.
 */
export const MACHINE_CAPS = ["CHOWN", "DAC_OVERRIDE", "FOWNER", "FSETID", "KILL", "SETGID", "SETUID", "NET_BIND_SERVICE", "AUDIT_WRITE", "SYS_CHROOT"];

/** The Docker API options of a lab machine; `diskLimit` false leaves out the storage size (drivers that cannot enforce it refuse it). */
export function machineCreateOptions(spec: MachineSpec, network: string, diskLimit: boolean): Docker.ContainerCreateOptions {
  const memory = spec.memoryMb * 1024 * 1024;
  return {
    name: spec.name,
    Image: spec.image,
    ...(spec.entrypoint ? { Entrypoint: spec.entrypoint, Cmd: [] } : {}),
    Hostname: spec.hostname,
    Env: spec.env,
    Labels: spec.labels,
    WorkingDir: spec.workDir,
    NetworkingConfig: { EndpointsConfig: { [network]: {} } },
    HostConfig: {
      NetworkMode: network,
      CapDrop: ["ALL"],
      CapAdd: spec.caps ?? MACHINE_CAPS,
      Privileged: false,
      ...(spec.noNewPrivileges ? { SecurityOpt: ["no-new-privileges"] } : {}),
      ReadonlyRootfs: false,
      Memory: memory,
      MemorySwap: memory,
      PidsLimit: spec.pidsLimit,
      NanoCpus: Math.round(spec.cpus * 1e9),
      Runtime: spec.containerRuntime,
      Init: true,
      AutoRemove: false,
      ...(diskLimit ? { StorageOpt: { size: `${spec.diskMb}m` } } : {}),
      Ulimits: [{ Name: "core", Soft: 0, Hard: 0 }],
    },
  };
}

class DockerMachine implements Machine {
  constructor(
    private readonly docker: Docker,
    private readonly container: Docker.Container,
    readonly id: string,
    private readonly releaseNetwork: (name: string) => Promise<void>,
  ) {}

  async exec(req: MachineExecRequest): Promise<MachineExecResult> {
    const exec = await this.container.exec({
      Cmd: req.cmd,
      ...(req.user ? { User: req.user } : {}),
      ...(req.cwd ? { WorkingDir: req.cwd } : {}),
      ...(req.env ? { Env: req.env } : {}),
      AttachStdin: true,
      AttachStdout: true,
      AttachStderr: true,
      Tty: false,
    });
    const out = collector(req.stdoutLimit, Number.MAX_SAFE_INTEGER, () => undefined);
    const err = collector(req.stderrLimit, Number.MAX_SAFE_INTEGER, () => undefined);
    // a tee keeps the collector's text and hands each chunk on as it arrives
    const tee = (c: ReturnType<typeof collector>, source: "stdout" | "stderr") =>
      req.onData
        ? new Writable({
            write(chunk: Buffer, _enc, cb) {
              c.stream.write(chunk);
              req.onData!(chunk, source);
              cb();
            },
          })
        : c.stream;
    const started = performance.now();
    const stream = await exec.start({ hijack: true, stdin: true });
    this.docker.modem.demuxStream(stream, tee(out, "stdout"), tee(err, "stderr"));
    const finished = new Promise<void>((resolve) => {
      stream.on("end", resolve);
      stream.on("close", resolve);
      stream.on("error", resolve);
    });
    let timedOut = false;
    const hardStop = new Promise<void>((resolve) =>
      setTimeout(() => {
        timedOut = true;
        resolve();
      }, req.timeoutMs).unref(),
    );
    if (req.stdin) stream.write(req.stdin);
    stream.end();
    await Promise.race([finished, hardStop]);
    stream.destroy();
    let exitCode: number | null = null;
    try {
      const info = await exec.inspect();
      exitCode = info.Running ? null : info.ExitCode;
    } catch {
      exitCode = null;
    }
    return { exitCode, stdout: out.text(), stderr: err.text(), timedOut: timedOut && exitCode === null, elapsedMs: Math.round(performance.now() - started) };
  }

  async openTerminal(opts: { user: string; cwd: string; cols: number; rows: number }): Promise<Terminal> {
    const exec = await this.container.exec({
      Cmd: ["bash", "-l"],
      User: opts.user,
      WorkingDir: opts.cwd,
      Env: ["TERM=xterm-256color", "LANG=C.UTF-8"],
      AttachStdin: true,
      AttachStdout: true,
      AttachStderr: true,
      Tty: true,
    });
    const stream = await exec.start({ hijack: true, stdin: true, Tty: true });
    await exec.resize({ h: opts.rows, w: opts.cols }).catch(() => undefined);
    let closed = false;
    const closers: (() => void)[] = [];
    const close = () => {
      if (closed) return;
      closed = true;
      for (const cb of closers) cb();
    };
    stream.on("end", close);
    stream.on("close", close);
    stream.on("error", close);
    return {
      write: (data) => void (closed || stream.write(data)),
      resize: (cols, rows) => void exec.resize({ h: rows, w: cols }).catch(() => undefined),
      onData: (cb) => void stream.on("data", (chunk: Buffer) => cb(chunk)),
      onClose: (cb) => void (closed ? cb() : closers.push(cb)),
      close: () => {
        stream.destroy();
        close();
      },
    };
  }

  async putArchive(dir: string, tar: Buffer) {
    await this.container.putArchive(tar, { path: dir });
  }

  async address() {
    const info = await this.container.inspect();
    // a machine is on exactly one network, its own
    return Object.values(info.NetworkSettings.Networks ?? {}).find((n) => n.IPAddress)?.IPAddress || null;
  }

  async remove() {
    const info = await this.container.inspect().catch(() => null);
    const networks = Object.keys(info?.NetworkSettings.Networks ?? {}).filter((n) => n.startsWith(MACHINE_NET_PREFIX));
    try {
      await this.container.remove({ force: true, v: true });
    } finally {
      for (const name of networks) await this.releaseNetwork(name);
    }
  }
}

/** The Docker host as the session code sees it: the egress proxy, and the machines each on a network of their own. */
export class DockerodeLab implements LabDocker {
  /** Machine networks being set up: not orphans yet, and not for `reconnectProxy` to touch. */
  private readonly inflight = new Set<string>();
  private allocation: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly docker: Docker,
    private readonly config: Config,
    private readonly log: (message: string) => void = console.log,
  ) {}

  static fromSocket(config: Config, log?: (message: string) => void) {
    return new DockerodeLab(new Docker({ socketPath: config.docker.socketPath }), config, log);
  }

  /** The egress network by exact name, created (labelled) when it is missing. */
  private async ensureEgressNetwork(): Promise<void> {
    const name = this.config.lab.egressNetworkName;
    const find = async () => (await this.docker.listNetworks({ filters: { name: [name] } })).find((n) => n.Name === name);
    if (await find()) return;
    try {
      await this.docker.createNetwork({ Name: name, Driver: "bridge", Labels: { [LAB_INFRA_LABEL]: "1" } });
      this.log(`created network ${name}`);
    } catch (err) {
      if (statusOf(err) !== 409) throw err;
    }
    if (!(await find())) throw new Error(`network ${name} could not be created`);
  }

  async ensureInfra() {
    const pool = checkPool(this.config.lab.pool);
    await this.ensureEgressNetwork();
    await this.ensureProxy(pool);
    await this.reconnectProxy();
    await this.removeLegacyNetwork();
  }

  private async ensureProxy(pool: string) {
    const { lab } = this.config;
    const existing = this.docker.getContainer(lab.proxyContainer);
    const info = await existing.inspect().catch(() => null);
    const currentImageId = await this.docker.getImage(lab.proxyImage).inspect().then((i) => i.Id).catch(() => null);
    if (info) {
      const env: string[] = info.Config.Env ?? [];
      const healthy =
        info.State.Running &&
        env.includes(`LAB_POOL=${pool}`) &&
        info.Config.Image === lab.proxyImage &&
        info.Image === currentImageId &&
        Boolean(info.NetworkSettings.Networks?.[lab.egressNetworkName]) &&
        Boolean(info.NetworkSettings.Ports?.["3129/tcp"]?.some((p: { HostPort: string }) => p.HostPort === String(lab.proxyHostPort)));
      if (healthy) return;
      this.log(`recreating ${lab.proxyContainer}: it is stopped or differs from the configuration`);
      await existing.remove({ force: true }).catch(() => undefined);
    }
    const container = await this.docker.createContainer({
      name: lab.proxyContainer,
      Image: lab.proxyImage,
      Env: [`LAB_POOL=${pool}`],
      Labels: { [LAB_INFRA_LABEL]: "1" },
      ExposedPorts: { "3128/tcp": {}, "3129/tcp": {} },
      HostConfig: {
        NetworkMode: lab.egressNetworkName,
        PortBindings: { "3129/tcp": [{ HostIp: "127.0.0.1", HostPort: String(lab.proxyHostPort) }] },
        RestartPolicy: { Name: "unless-stopped" },
        Init: true,
        CapDrop: ["ALL"],
        CapAdd: ["CHOWN", "DAC_OVERRIDE", "FOWNER", "SETUID", "SETGID"],
        SecurityOpt: ["no-new-privileges"],
        Memory: 256 * 1024 * 1024,
        MemorySwap: 256 * 1024 * 1024,
        PidsLimit: 256,
      },
    });
    await container.start();
    this.log(`started ${lab.proxyContainer} (${lab.proxyImage}), machine pool ${pool}, 127.0.0.1:${lab.proxyHostPort} -> 3129`);
  }

  /** A recreated proxy has lost its place on the networks of the machines that still run; this puts it back. */
  private async reconnectProxy() {
    const proxy = await this.docker.getContainer(this.config.lab.proxyContainer).inspect();
    const networks = await this.docker.listNetworks({ filters: { label: [MACHINE_NET_LABEL] } });
    for (const n of networks) {
      if (proxy.NetworkSettings.Networks?.[n.Name] || this.inflight.has(n.Name)) continue;
      await this.connectProxy(n.Name).catch((err) => this.log(`joining ${this.config.lab.proxyContainer} to ${n.Name} failed: ${err?.message ?? err}`));
    }
  }

  private async removeLegacyNetwork() {
    const found = (await this.docker.listNetworks({ filters: { name: [LEGACY_NETWORK] } })).find((n) => n.Name === LEGACY_NETWORK && n.Labels?.[LAB_INFRA_LABEL]);
    if (!found) return;
    await this.docker.getNetwork(found.Id).remove().then(
      () => this.log(`removed the old shared network ${LEGACY_NETWORK}`),
      (err) => this.log(`the old shared network ${LEGACY_NETWORK} is still in use, left in place: ${err?.message ?? err}`),
    );
  }

  private connectProxy(network: string) {
    const { proxyContainer } = this.config.lab;
    return this.docker.getNetwork(network).connect({ Container: proxyContainer, EndpointConfig: { Aliases: [proxyContainer] } });
  }

  /** A machine's own internal network: a /28 from the pool that no existing network uses, retried when Docker or the host's routes say another one took it. */
  private newMachineNetwork(machineName: string): Promise<string> {
    const make = async () => {
      const name = `${MACHINE_NET_PREFIX}${randomUUID().slice(0, 10)}`;
      const pool = checkPool(this.config.lab.pool);
      this.inflight.add(name);
      for (let attempt = 0; ; attempt++) {
        const used = (await this.docker.listNetworks()).flatMap((n) => (n.IPAM?.Config ?? []).map((c: { Subnet?: string }) => c.Subnet ?? ""));
        const subnet = pickSubnet(pool, used, randomInt(0, 2 ** 31 - 1));
        if (!subnet) {
          this.inflight.delete(name);
          throw new Error(`the lab pool ${pool} has no free subnet left`);
        }
        try {
          await this.docker.createNetwork({
            Name: name,
            Driver: "bridge",
            Internal: true,
            Labels: { [LAB_INFRA_LABEL]: "1", [MACHINE_NET_LABEL]: machineName },
            IPAM: { Driver: "default", Config: [{ Subnet: subnet }] },
          });
          return name;
        } catch (err) {
          if (attempt < 5 && /overlap|already in use|conflict/i.test(String((err as Error)?.message ?? err))) continue;
          this.inflight.delete(name);
          throw err;
        }
      }
    };
    // one allocation at a time: two machines starting together must not pick the same free subnet
    const run = this.allocation.then(make);
    this.allocation = run.catch(() => undefined);
    return run;
  }

  /** Takes the proxy off a machine's network and removes the network. Both steps tolerate "already gone". */
  private async releaseNetwork(name: string) {
    const net = this.docker.getNetwork(name);
    await net.disconnect({ Container: this.config.lab.proxyContainer, Force: true }).catch(() => undefined);
    await net.remove().catch((err) => {
      if (statusOf(err) !== 404) this.log(`removing network ${name} failed: ${err?.message ?? err}`);
    });
  }

  async hasImage(name: string) {
    return this.docker
      .getImage(name)
      .inspect()
      .then(() => true)
      .catch(() => false);
  }

  async imageId(name: string) {
    return this.docker.getImage(name).inspect().then((i) => i.Id as string, () => null);
  }

  async commit(machine: Machine, ref: string, changes: string[]) {
    const at = ref.lastIndexOf(":");
    await this.docker.getContainer(machine.id).commit({ repo: ref.slice(0, at), tag: ref.slice(at + 1), changes: changes.join("\n"), comment: "cinx lab recipe", pause: true });
  }

  async markImageUsed(ref: string, day: number) {
    const key = ref.slice(ref.lastIndexOf(":") + 1);
    const stale = await this.docker.listImages({ filters: { reference: [`${RECIPE_USED_REPO}:${key}-*`] } });
    await this.docker.getImage(ref).tag({ repo: RECIPE_USED_REPO, tag: `${key}-${day}` });
    for (const img of stale) {
      for (const tag of img.RepoTags ?? []) {
        if (tag.startsWith(`${RECIPE_USED_REPO}:${key}-`) && tag !== `${RECIPE_USED_REPO}:${key}-${day}`) await this.docker.getImage(tag).remove().catch(() => undefined);
      }
    }
  }

  async listRecipeImages(): Promise<RecipeImageInfo[]> {
    const images = await this.docker.listImages({ filters: { reference: [RECIPE_REPO, `${RECIPE_USED_REPO}:*`] } });
    const containers = await this.docker.listContainers({ all: true });
    const used = new Set(containers.map((c) => c.ImageID));
    const out: RecipeImageInfo[] = [];
    for (const img of images) {
      const tags = img.RepoTags ?? [];
      const ref = tags.find((t) => t.startsWith(`${RECIPE_REPO}:`));
      if (!ref) continue;
      const days = tags.filter((t) => t.startsWith(`${RECIPE_USED_REPO}:`)).map((t) => Number(t.split("-").pop())).filter(Number.isFinite);
      const lastUsedMs = days.length ? Math.max(...days) * 86_400_000 : img.Created * 1000;
      out.push({ id: img.Id, ref, createdMs: img.Created * 1000, lastUsedMs, inUse: used.has(img.Id) });
    }
    return out;
  }

  async removeImage(id: string) {
    await this.docker.getImage(id).remove({ force: true });
  }

  async createMachine(spec: MachineSpec): Promise<Machine> {
    const network = await this.newMachineNetwork(spec.name);
    try {
      await this.connectProxy(network);
      let diskLimit = true;
      for (;;) {
        let container: Docker.Container | null = null;
        try {
          container = await this.docker.createContainer(machineCreateOptions(spec, network, diskLimit));
          await container.start();
          return new DockerMachine(this.docker, container, container.id, (name) => this.releaseNetwork(name));
        } catch (err) {
          if (container) await container.remove({ force: true }).catch(() => undefined);
          const message = String((err as Error)?.message ?? err);
          // Docker Desktop and most drivers cannot cap the disk; the machine then runs without the limit
          if (diskLimit && /storage-opt|storage option|quota|pquota/i.test(message)) {
            this.log(`this Docker storage driver cannot limit a machine's disk (${message.trim().slice(0, 160)}); starting without the limit`);
            diskLimit = false;
            continue;
          }
          throw err;
        }
      }
    } catch (err) {
      await this.releaseNetwork(network);
      throw err;
    } finally {
      this.inflight.delete(network);
    }
  }

  attach(id: string): Machine {
    return new DockerMachine(this.docker, this.docker.getContainer(id), id, (name) => this.releaseNetwork(name));
  }

  async sweepNetworks(): Promise<number> {
    const networks = await this.docker.listNetworks({ filters: { label: [MACHINE_NET_LABEL] } });
    if (networks.length === 0) return 0;
    const machines = await this.docker.listContainers({ all: true, filters: { label: ["cinx.runner=1"] } });
    const names = new Set(machines.map((c) => (c.Names?.[0] ?? "").replace(/^\//, "")));
    let removed = 0;
    for (const n of networks) {
      if (this.inflight.has(n.Name) || names.has(n.Labels?.[MACHINE_NET_LABEL] ?? "")) continue;
      await this.releaseNetwork(n.Name);
      removed++;
    }
    return removed;
  }

  async list(): Promise<MachineInfo[]> {
    const all = await this.docker.listContainers({ all: true, filters: { label: ["cinx.runner=1"] } });
    return all
      .filter((c) => c.Labels?.[LABELS.session] || c.Labels?.[LABELS.validation] || c.Names?.some((n) => n.startsWith(`/${BUILD_NAME_PREFIX}`)))
      .map((c) => {
        const networks = Object.keys(c.NetworkSettings?.Networks ?? {});
        // on a network, but none of its own: made by the first design (one shared network)
        const legacyNetwork = networks.length > 0 && !networks.some((n) => n.startsWith(MACHINE_NET_PREFIX));
        return { id: c.Id, name: (c.Names?.[0] ?? "").replace(/^\//, ""), labels: c.Labels ?? {}, createdMs: c.Created * 1000, running: c.State === "running", legacyNetwork };
      });
  }
}
