import { randomBytes } from "node:crypto";
import type { Config } from "./config.js";
import { parseReports } from "./report.js";
import { Sandbox, SANDBOX_UID, shell, WORK_DIR, type DockerClient } from "./sandbox.js";
import type { Stack } from "./stacks.js";
import { parentDirs, splitName, tarArchive, type TarEntry } from "./tar.js";
import type { LabRunCompleted, LabRunRequested, ProjectBundle } from "./types.js";

export interface ProjectDeps {
  docker: DockerClient;
  stacks: Map<string, Stack>;
  config: Config;
  now?: () => Date;
}

/** The contract's ceiling on a run's time limit; the stale-container sweep must not collect a container younger than this. */
export const PROJECT_MAX_RUN_MS = 300_000;
/** What the layout steps may add to the run's own limit before the container is abandoned. */
const LAYOUT_ALLOWANCE_MS = 90_000;
const LOG_BYTES = 16 * 1024;
const REPORT_BYTES = 8 * 1024 * 1024;
const REPORT_DIR = `${WORK_DIR}/.cinx-report`;
const LOG_FILE = "/tmp/.cinx-run.log";
const FILE_SEPARATOR = "<!--CINX-FILE-->";

/** The first segment of a path an attempt may not use: `node_modules` is the stack's link, `.cinx*` the runner's own. */
const reservedSegment = (s: string) => s === "node_modules" || s.startsWith(".cinx");

/** Why an attempt's file path cannot be used, or null. Paths are relative, plain, and never a lab's or a stack's file. */
export function refusePath(path: string, fixed: ReadonlySet<string>): string | null {
  const segments = path.split("/");
  if (!path || path.startsWith("/") || path.includes("\\") || /[\u0000-\u001f]/.test(path)) return `the path "${printable(path)}" is not a relative path`;
  if (segments.some((s) => s === "" || s === "." || s === "..")) return `the path "${printable(path)}" is not a plain relative path`;
  if (segments.some(reservedSegment) || !splitName(path)) return `the path "${printable(path)}" is reserved`;
  for (const f of fixed) {
    if (path === f || f.startsWith(`${path}/`) || path.startsWith(`${f}/`)) return `the path "${printable(path)}" is reserved by the lab`;
  }
  return null;
}

const printable = (s: string) => s.replace(/[\u0000-\u001f]/g, "?").slice(0, 120);

/** The first problem among the attempt's file paths, or null. An attempt is refused whole: a half-written project grades nothing. */
export function refuseFiles(files: Record<string, string>, fixed: ReadonlySet<string>): string | null {
  for (const path of Object.keys(files)) {
    const why = refusePath(path, fixed);
    if (why) return `Refused: ${why}.`;
  }
  return null;
}

/** The files the runner writes as root: the bundle's, minus hidden tests on a run, plus the stack's own from the catalog. */
export function fixedFiles(stack: Stack, bundle: ProjectBundle, purpose: LabRunRequested["purpose"]): { path: string; content: string }[] {
  const fromBundle = bundle.files
    .filter((f) => f.role !== "STACK" && (f.role !== "HIDDEN_TEST" || purpose !== "RUN"))
    .map((f) => ({ path: f.path, content: f.content }));
  return [...fromBundle, ...stack.files];
}

/**
 * Lays the project out: the attempt's files as the sandbox user, then (as root) the fixed files read-only in root-owned
 * directories, the image's stack overlay (a pom.xml, a conftest.py), `node_modules` (root-owned, a link per installed
 * package, plus the two cache directories Vite writes to), the report directory
 * (mode 0733: the tests may create files in it but not list it) and a root-owned, read-only work dir.
 */
const LAYOUT_SCRIPT = `set -e
tar -x -f - -C ${WORK_DIR}
if [ -d /opt/stack/overlay ]; then
  (cd /opt/stack/overlay && find . -type f) | while IFS= read -r f; do install -D -m 0444 -o 0 -g 0 "/opt/stack/overlay/$f" "${WORK_DIR}/$f"; done
fi
if [ -d /opt/stack/node_modules ]; then
  mkdir ${WORK_DIR}/node_modules
  for e in /opt/stack/node_modules/* /opt/stack/node_modules/.bin; do ln -s "$e" ${WORK_DIR}/node_modules/; done
  install -d -o ${SANDBOX_UID} -g ${SANDBOX_UID} -m 0755 ${WORK_DIR}/node_modules/.vite ${WORK_DIR}/node_modules/.vite-temp
fi
mkdir -m 0733 ${REPORT_DIR}
chown 0:0 ${WORK_DIR} && chmod 0555 ${WORK_DIR}`;

const textOf = (e: { stdout: string; stderr: string }) => [e.stdout, e.stderr].filter((t) => t.trim()).join("\n").trim();

/** The last `maxBytes` of UTF-8 text, never starting inside a character. */
export function lastBytes(text: string, maxBytes: number): string {
  const buf = Buffer.from(text, "utf8");
  if (buf.length <= maxBytes) return text;
  return buf.subarray(buf.length - maxBytes).toString("utf8").replace(/^�+/, "");
}

const result = (job: LabRunRequested, body: Omit<LabRunCompleted, "attemptId" | "compileOutput" | "cases" | "startedAt" | "finishedAt">, startedAt: string, finishedAt: string): LabRunCompleted => ({
  attemptId: job.attemptId,
  compileOutput: null,
  cases: [],
  ...body,
  startedAt,
  finishedAt,
});

/**
 * Grades a PROJECT attempt: one container, the files laid out as `LAYOUT_SCRIPT` says, the stack's test command under the
 * run's whole time limit, its JUnit XML read back as root. Throws only for the runner's own failures.
 */
export async function gradeProject(job: LabRunRequested, bundle: ProjectBundle, deps: ProjectDeps): Promise<LabRunCompleted> {
  const now = deps.now ?? (() => new Date());
  const startedAt = now().toISOString();
  const stack = deps.stacks.get(job.runtimeId);
  if (!stack) throw new Error(`unknown stack ${job.runtimeId}`);
  if (bundle.stackId !== stack.id) throw new Error(`the bundle is for stack ${bundle.stackId}, the job for ${stack.id}`);
  const files = job.files ?? {};
  const fixed = fixedFiles(stack, bundle, job.purpose);
  // every path the lab owns is reserved, hidden tests too, whether or not this purpose writes them
  const reserved = new Set([...bundle.files.map((f) => f.path), ...stack.stackFiles]);
  const refusal = refuseFiles(files, reserved);
  if (refusal) return result(job, { outcome: "BUILD_ERROR", tests: [], buildLog: refusal }, startedAt, now().toISOString());

  const limitMs = job.limits.timeLimitMs;
  const sandbox = await Sandbox.openProject(deps.docker, stack, { memoryLimitMb: job.limits.memoryLimitMb, attemptId: job.attemptId, config: deps.config, timeoutMs: limitMs + LAYOUT_ALLOWANCE_MS });
  try {
    const mtime = Math.floor(now().getTime() / 1000);
    const step = { timeoutMs: 60_000, stdoutLimit: 4096, stderrLimit: 4096 };
    const own: TarEntry[] = [
      ...parentDirs(Object.keys(files)).map((path) => ({ path, mode: 0o755, uid: SANDBOX_UID, gid: SANDBOX_UID })),
      ...Object.entries(files).map(([path, content]) => ({ path, content, mode: 0o644, uid: SANDBOX_UID, gid: SANDBOX_UID })),
    ];
    const wrote = await sandbox.run(["tar", "-x", "-f", "-", "-C", WORK_DIR], { ...step, stdinBytes: tarArchive(own, mtime) });
    if (wrote.exitCode !== 0) throw new Error(`could not write the attempt's files: ${textOf(wrote) || `exit ${wrote.exitCode}`}`);

    const root: TarEntry[] = [
      ...parentDirs(fixed.map((f) => f.path)).map((path) => ({ path, mode: 0o555, uid: 0, gid: 0 })),
      ...fixed.map((f) => ({ path: f.path, content: f.content, mode: 0o444, uid: 0, gid: 0 })),
    ];
    const laid = await sandbox.run(["sh", "-c", LAYOUT_SCRIPT], { ...step, user: "0", stdinBytes: tarArchive(root, mtime) });
    if (laid.exitCode !== 0) throw new Error(`could not lay out the fixed files: ${textOf(laid) || `exit ${laid.exitCode}`}`);

    const id = randomBytes(16).toString("hex");
    const command = stack.test.replaceAll("{report}", `${REPORT_DIR}/${id}.xml`).replaceAll("{reportDir}", `${REPORT_DIR}/${id}`);
    const ran = await sandbox.run(shell(`${command} >${LOG_FILE} 2>&1`), { timeoutMs: limitMs, stdoutLimit: 1024 });
    const timedOut = ran.timedOut;

    const documents = await readReport(sandbox, stack, id);
    const known = new Set([...reserved, ...Object.keys(files)]);
    const parsed = parseReports(documents, known);

    const log = (await sandbox.run(["tail", "-c", String(LOG_BYTES), LOG_FILE], { timeoutMs: 10_000, stdoutLimit: LOG_BYTES + 1024 })).stdout;
    const notes: string[] = [];
    if (timedOut) notes.push("Time limit exceeded.");
    else if (parsed.tests.length === 0 && !log.trim()) notes.push(`No test report was produced (exit code ${ran.exitCode ?? "unknown"}).`);
    else if (ran.exitCode === 137) notes.push("The run was killed, probably for lack of memory.");
    // Vitest says why a file did not load only in the report, never in its output
    if (parsed.collectionError && !log.includes(parsed.collectionError)) notes.push(parsed.collectionError);
    // the report path is random per attempt; the frameworks print it, so it is scrubbed
    const buildLog = lastBytes([log.replaceAll(id, "<report>").trimEnd(), ...notes].filter(Boolean).join("\n"), LOG_BYTES);
    const finishedAt = now().toISOString();

    if (timedOut) return result(job, { outcome: "TIME_LIMIT", tests: parsed.tests, buildLog }, startedAt, finishedAt);
    if (parsed.tests.length === 0 || parsed.collectionError) return result(job, { outcome: "BUILD_ERROR", tests: [], buildLog }, startedAt, finishedAt);
    return result(job, { outcome: "OK", tests: parsed.tests, buildLog }, startedAt, finishedAt);
  } finally {
    await sandbox.close();
  }
}

/** The run's XML documents, read as root (the directory is not listable by the tests): one file, or the files of a directory. */
async function readReport(sandbox: Sandbox, stack: Stack, id: string): Promise<string[]> {
  const base = { user: "0", timeoutMs: 30_000, stdoutLimit: REPORT_BYTES, stderrLimit: 1024 };
  const script = stack.reportDir
    ? `for f in "$1"/TEST-*.xml; do if [ -f "$f" ] && [ ! -L "$f" ]; then cat "$f"; printf '\\n${FILE_SEPARATOR}\\n'; fi; done`
    : `if [ -f "$1" ] && [ ! -L "$1" ]; then cat "$1"; fi`;
  const path = stack.reportDir ? `${REPORT_DIR}/${id}` : `${REPORT_DIR}/${id}.xml`;
  const res = await sandbox.run(["sh", "-c", script, "sh", path], base);
  if (res.stdoutExceeded) return [];
  return res.stdout.split(FILE_SEPARATOR).filter((d) => d.trim());
}
