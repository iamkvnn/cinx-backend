/** What the session code needs from a lab machine; `labdocker.ts` implements it on Docker, the tests with a fake. */

export interface MachineExecRequest {
  cmd: string[];
  /** The exec's user; the image's own (root) when absent. */
  user?: string;
  cwd?: string;
  env?: string[];
  stdin?: string;
  /** A hard stop for the caller's wait. The process is not killed: the command itself runs under `timeout`. */
  timeoutMs: number;
  stdoutLimit: number;
  stderrLimit: number;
  /** Called with each chunk as it arrives, in arrival order across both streams; the collected text is kept as usual. */
  onData?: (chunk: Buffer, source: "stdout" | "stderr") => void;
}

export interface MachineExecResult {
  exitCode: number | null;
  stdout: string;
  stderr: string;
  timedOut: boolean;
  elapsedMs: number;
}

/** A shell on a pseudo-terminal. */
export interface Terminal {
  write(data: string): void;
  resize(cols: number, rows: number): void;
  onData(cb: (chunk: Buffer) => void): void;
  onClose(cb: () => void): void;
  close(): void;
}

export interface Machine {
  readonly id: string;
  exec(req: MachineExecRequest): Promise<MachineExecResult>;
  openTerminal(opts: { user: string; cwd: string; cols: number; rows: number }): Promise<Terminal>;
  /** Unpacks a tar archive into a directory of the machine (the Docker daemon extracts it; owners come from the archive). */
  putArchive(dir: string, tar: Buffer): Promise<void>;
  /** The machine's address on its own network, null when it has none (yet). */
  address(): Promise<string | null>;
  remove(): Promise<void>;
}

/** What a machine is created with (the Docker options are derived from it in `labdocker.ts`). */
export interface MachineSpec {
  image: string;
  name: string;
  hostname: string;
  workDir: string;
  containerRuntime: string;
  cpus: number;
  memoryMb: number;
  diskMb: number;
  pidsLimit: number;
  labels: Record<string, string>;
  env: string[];
  /** Capabilities kept after `CapDrop: ALL`; the ROOT set when absent. */
  caps?: string[];
  /** Docker's `no-new-privileges`: a STANDARD machine has it, so a setuid binary never raises anyone. */
  noNewPrivileges?: boolean;
  /** Replaces the image's entrypoint (a recipe build container only sleeps). */
  entrypoint?: string[];
}

/** A recipe image found on the host. */
export interface RecipeImageInfo {
  id: string;
  /** `cinx-lab-recipe:<key>`. */
  ref: string;
  createdMs: number;
  /** The newest use mark, else the creation time. */
  lastUsedMs: number;
  /** Some container, running or not, was made from it. */
  inUse: boolean;
}

/** A machine found on the host by its labels, at start-up. */
export interface MachineInfo {
  id: string;
  name: string;
  labels: Record<string, string>;
  /** Epoch ms. */
  createdMs: number;
  running: boolean;
  /** On a network, but not one of its own: made before each machine had its own. */
  legacyNetwork?: boolean;
}

/** Label names on a lab machine. The runner's own `cinx.runner=1` is on every container it makes. */
export const LABELS = {
  session: "cinx.runner.session",
  expires: "cinx.runner.expires",
  idle: "cinx.runner.idle",
  validation: "cinx.runner.validation",
  workDir: "cinx.runner.workdir",
  preview: "cinx.runner.preview",
  purpose: "cinx.runner.purpose",
  profile: "cinx.runner.profile",
} as const;

/** Name prefix of a recipe build container: it carries no session label, so sweeps tell it by name. */
export const BUILD_NAME_PREFIX = "cinx-lab-build-";
/** Repository of the cached recipe images, and of the marks that say when one was last used. */
export const RECIPE_REPO = "cinx-lab-recipe";
export const RECIPE_USED_REPO = "cinx-lab-recipe-used";

/** Label on a machine's own network; its value is the machine's container name, which is how an orphan network is told from a live one. */
export const MACHINE_NET_LABEL = "cinx.runner.lab.machine";

export interface LabDocker {
  /** Makes sure the egress network and the proxy exist and run, and that the proxy sits on every machine's network. Idempotent. */
  ensureInfra(): Promise<void>;
  hasImage(name: string): Promise<boolean>;
  /** The image's content id, null when it is not on the host. */
  imageId(name: string): Promise<string | null>;
  /** `docker commit` of a (build) machine into `repo:tag`, with Dockerfile-style `changes` (ENTRYPOINT, LABEL...). */
  commit(machine: Machine, ref: string, changes: string[]): Promise<void>;
  /** Marks a recipe image as used on `day` (epoch day), replacing its older mark. */
  markImageUsed(ref: string, day: number): Promise<void>;
  listRecipeImages(): Promise<RecipeImageInfo[]>;
  removeImage(id: string): Promise<void>;
  /** Creates the machine's own internal network, joins the proxy to it, then starts the machine; `remove()` undoes all three. */
  createMachine(spec: MachineSpec): Promise<Machine>;
  /** Removes per-machine networks whose machine no longer exists; returns how many. */
  sweepNetworks(): Promise<number>;
  attach(id: string): Machine;
  list(): Promise<MachineInfo[]>;
}

/** The proxy variables every process of a machine inherits; the login shell and apt read the same address from files in the image. */
export const PROXY_URL = "http://lab-proxy:3128";
export const NO_PROXY = "localhost,127.0.0.1";
export const MACHINE_ENV = [
  `http_proxy=${PROXY_URL}`,
  `https_proxy=${PROXY_URL}`,
  `no_proxy=${NO_PROXY}`,
  `HTTP_PROXY=${PROXY_URL}`,
  `HTTPS_PROXY=${PROXY_URL}`,
  `NO_PROXY=${NO_PROXY}`,
  "LANG=C.UTF-8",
];
