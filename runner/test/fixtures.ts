import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { Ajv } from "ajv";
import { default as addFormats } from "ajv-formats";
import { parse } from "yaml";
import type { Config } from "../src/config.ts";
import { parseCatalog, type Catalog } from "../src/runtimes.ts";
import type { ContainerSpec, DockerClient, ExecRequest, ExecResult, SandboxContainer } from "../src/sandbox.ts";
import type { LabBundle, LabRunRequested } from "../src/types.ts";

const here = dirname(fileURLToPath(import.meta.url));
export const repoRoot = resolve(here, "../..");

export const catalogText = readFileSync(resolve(repoRoot, "contracts/labs/cinx-lab-runtimes.yaml"), "utf8");
export const catalog: Catalog = parseCatalog(catalogText);

export const testConfig: Config = {
  port: 8094,
  maxParallel: 2,
  maxParallelProject: 1,
  auth: { clientId: "cinx-runner-service", clientSecret: "x", tokenUri: "http://kc/token" },
  learningBaseUrl: "http://learning",
  rabbit: { url: "", host: "localhost", port: 5672, user: "u", password: "p" },
  docker: { socketPath: "/var/run/docker.sock", containerRuntime: "runc", cpus: 1, pidsLimit: 256 },
  attemptTimeoutMs: 60_000,
  compileTimeoutMs: 30_000,
  runtimesFile: "",
  stacksFile: "",
  lab: {
    environmentsFile: "",
    maxSessions: 6,
    maxValidations: 2,
    maxParallelSession: 4,
    pool: "10.213.0.0/16",
    egressNetworkName: "cinx-lab-egress",
    proxyContainer: "lab-proxy",
    proxyImage: "cinx-lab-proxy:1",
    proxyHostPort: 3129,
    previewProxyHost: "127.0.0.1",
    previewProxyPort: 3129,
    allowRootOnRunc: true,
    maxRecipeBuilds: 2,
    recipeBuildTimeoutSec: 900,
    recipeImageGcDays: 14,
    ticketSecret: "test-secret",
  },
};

/** Validators for the contract's schemas, taken from the AsyncAPI file itself. */
export function contractValidators() {
  const doc = parse(readFileSync(resolve(repoRoot, "contracts/asyncapi/cinx-events.yaml"), "utf8")) as { components: { schemas: Record<string, unknown> } };
  const ajv = new Ajv({ strict: false, allErrors: true });
  addFormats.default ? addFormats.default(ajv) : (addFormats as unknown as (a: Ajv) => void)(ajv);
  const root = { components: doc.components };
  ajv.addSchema(root, "events");
  const get = (name: string) => ajv.getSchema(`events#/components/schemas/${name}`)!;
  return {
    completed: get("LabRunCompletedPayload"),
    requested: get("LabRunRequestedPayload"),
    headers: get("EventHeaders"),
    sessionRequested: get("LabSessionRequestedPayload"),
    sessionUpdated: get("LabSessionUpdatedPayload"),
  };
}

export const baseJob: LabRunRequested = {
  attemptId: "att-1",
  lessonId: "les-1",
  releaseId: "rel-1",
  contentHash: "hash-1",
  purpose: "SUBMIT",
  runtimeId: "python-3.12",
  source: "print(input())",
  customInput: null,
  caseIds: ["c1", "c2"],
  limits: { timeLimitMs: 3000, memoryLimitMb: 256, outputLimitBytes: 4096 },
};

export const programBundle: LabBundle = {
  releaseId: "rel-1",
  lessonId: "les-1",
  contentHash: "hash-1",
  mode: "PROGRAM",
  signature: null,
  comparator: "TOKENS",
  floatTolerance: 1e-6,
  timeLimitMs: 2000,
  memoryLimitMb: 256,
  sqlSetup: null,
  languages: [],
  cases: [
    { id: "c1", input: "hello\n", expected: "hello\n", visible: true, weight: 1 },
    { id: "c2", input: "world\n", expected: "world\n", visible: false, weight: 1 },
  ],
};

export const functionBundle: LabBundle = {
  ...programBundle,
  mode: "FUNCTION",
  comparator: "VALUE",
  signature: { functionName: "rowSums", params: [{ name: "grid", type: "int[][]" }], returnType: "int[]" },
  cases: [
    { id: "c1", input: "[[1,2],[3,4]]", expected: "[3,7]", visible: true, weight: 1 },
    { id: "c2", input: "[[5]]", expected: "[5]", visible: false, weight: 1 },
  ],
};

const ok = (over: Partial<ExecResult> = {}): ExecResult => ({
  exitCode: 0, stdout: "", stderr: "", timedOut: false, stdoutExceeded: false, stderrExceeded: false, elapsedMs: 5, ...over,
});

export type ExecHandler = (req: ExecRequest) => Partial<ExecResult> | undefined;

/** A Docker client that never touches Docker: it records what it is asked and answers execs from a handler. */
export class FakeDocker implements DockerClient {
  specs: ContainerSpec[] = [];
  execs: ExecRequest[] = [];
  removed = 0;
  createError: Error | null = null;
  constructor(public handler: ExecHandler = () => undefined) {}

  async createContainer(spec: ContainerSpec): Promise<SandboxContainer> {
    if (this.createError) throw this.createError;
    this.specs.push(spec);
    return {
      exec: async (req) => {
        this.execs.push(req);
        const isWrite = req.cmd[2] === 'cat > "$1"';
        return ok(isWrite ? undefined : this.handler(req));
      },
      peakMemoryKb: async () => 2048,
      remove: async () => {
        this.removed++;
      },
    };
  }
  async ping() {}
  async hasImage() {
    return true;
  }
  async sweepStale() {
    return 0;
  }
  /** The commands that ran a program (not a write, not the compiler). */
  runs() {
    return this.execs.filter((e) => e.cmd[0] === "sh" && e.cmd[1] === "-c" && e.cmd[2]?.includes("exec ") && !/javac|g\+\+|tsc/.test(e.cmd[2]));
  }
}
