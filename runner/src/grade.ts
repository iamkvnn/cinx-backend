import type { Config } from "./config.js";
import { functionFiles, programFiles } from "./drivers/index.js";
import { caseResult, cut, limitStatus, MAX_COMPILE_BYTES, MAX_STDOUT_BYTES, shiftLines } from "./results.js";
import type { Runtime } from "./runtimes.js";
import { Sandbox, shell, type DockerClient, type RunResult } from "./sandbox.js";
import { gradeSql } from "./sql.js";
import type { Comparator, LabBundle, LabCaseResult, LabRunCompleted, LabRunRequested } from "./types.js";

export interface GradeDeps {
  docker: DockerClient;
  runtimes: Map<string, Runtime>;
  config: Config;
  now?: () => Date;
}

/** What one grading pass fills in; `gradeAttempt` adds the ids and the timestamps. */
export interface GradeBody {
  outcome: LabRunCompleted["outcome"];
  compileOutput: string | null;
  customOutput?: string | null;
  cases: LabCaseResult[];
}

/** A compiled-away or failed step's message: stdout and stderr together, cut to the contract's 8 KB. */
function messageOf(res: RunResult, fileName: string, offset: number) {
  const text = [res.stdout, res.stderr].filter((t) => t.trim()).join("\n");
  return cut(shiftLines(text, fileName, offset), MAX_COMPILE_BYTES);
}

/** VALUE is for FUNCTION labs; a PROGRAM lab that arrives with it is compared exactly. */
function comparatorOf(bundle: LabBundle): Comparator {
  return bundle.mode === "PROGRAM" && bundle.comparator === "VALUE" ? "EXACT" : bundle.comparator;
}

async function gradeInSandbox(sandbox: Sandbox, runtime: Runtime, job: LabRunRequested, bundle: LabBundle, deps: GradeDeps): Promise<GradeBody> {
  const { limits } = job;
  const driver =
    bundle.mode === "FUNCTION" ? functionFiles(runtime, bundle.signature, job.source) : programFiles(runtime, job.source);
  for (const [name, content] of Object.entries(driver.files)) await sandbox.writeFile(name, content);
  const sourceName = bundle.mode === "FUNCTION" ? runtime.fileName : runtime.programFileName;

  if (runtime.compile) {
    const compiled = await sandbox.run(shell(runtime.compile), {
      timeoutMs: deps.config.compileTimeoutMs,
      stdoutLimit: MAX_COMPILE_BYTES,
      stderrLimit: MAX_COMPILE_BYTES,
    });
    if (compiled.timedOut) return { outcome: "COMPILE_ERROR", compileOutput: "Compilation timed out.", cases: [] };
    if (compiled.exitCode !== 0) {
      return { outcome: "COMPILE_ERROR", compileOutput: messageOf(compiled, sourceName, driver.lineOffset), cases: [] };
    }
  }

  const runCmd = shell(runtime.run);
  const stdinOf = (input: string) => (bundle.mode === "FUNCTION" && !input.endsWith("\n") ? `${input}\n` : input);

  if (job.purpose === "RUN" && job.customInput != null) {
    const res = await sandbox.run(runCmd, { stdin: stdinOf(job.customInput), timeoutMs: limits.timeLimitMs, stdoutLimit: Math.min(limits.outputLimitBytes, MAX_STDOUT_BYTES) });
    const failure = limitStatus(res) ?? (res.attemptExpired ? "TIME_LIMIT" : null);
    const notes: Record<string, string> = {
      TIME_LIMIT: "Time limit exceeded.",
      OUTPUT_LIMIT: "Output limit exceeded.",
      MEMORY_LIMIT: "Memory limit exceeded.",
    };
    const stderr = shiftLines(res.stderr, sourceName, driver.lineOffset).trim();
    const parts = [res.stdout, failure ? (stderr ? `${stderr}\n` : "") + (notes[failure] ?? "") : stderr].filter((p) => p.trim());
    return { outcome: "OK", compileOutput: null, customOutput: cut(parts.join("\n"), MAX_STDOUT_BYTES), cases: [] };
  }

  const comparator = comparatorOf(bundle);
  const byId = new Map(bundle.cases.map((c) => [c.id, c]));
  const cases: LabCaseResult[] = [];
  for (const id of job.caseIds) {
    const c = byId.get(id);
    if (!c) throw new Error(`the bundle has no case ${id}`);
    const res = await sandbox.run(runCmd, { stdin: stdinOf(c.input), timeoutMs: limits.timeLimitMs, stdoutLimit: limits.outputLimitBytes });
    cases.push(
      caseResult(id, res, await sandbox.peakMemoryKb(), {
        outputLimit: limits.outputLimitBytes,
        expected: c.expected,
        collectOnly: job.purpose === "EXPECTED",
        comparator,
        tolerance: bundle.floatTolerance,
        fileName: sourceName,
        lineOffset: driver.lineOffset,
      }),
    );
  }
  return { outcome: "OK", compileOutput: null, cases };
}

/** Grades one attempt in a fresh sandbox. Throws only for the runner's own failures (Docker, a bad bundle); the caller reports those as INTERNAL_ERROR. */
export async function gradeAttempt(job: LabRunRequested, bundle: LabBundle, deps: GradeDeps): Promise<LabRunCompleted> {
  const now = deps.now ?? (() => new Date());
  const startedAt = now().toISOString();
  const runtime = deps.runtimes.get(job.runtimeId);
  if (!runtime) throw new Error(`unknown runtime ${job.runtimeId}`);
  const sandbox = await Sandbox.open(deps.docker, runtime, { memoryLimitMb: job.limits.memoryLimitMb, attemptId: job.attemptId, config: deps.config });
  try {
    const body =
      runtime.language === "sql" ? await gradeSql(sandbox, job, bundle, comparatorOf(bundle), deps.config) : await gradeInSandbox(sandbox, runtime, job, bundle, deps);
    return { attemptId: job.attemptId, ...body, startedAt, finishedAt: now().toISOString() };
  } finally {
    await sandbox.close();
  }
}

/** The result that reports a failure of the runner itself: no cases, and the attempt is not charged. */
export function internalError(attemptId: string, startedAt: string, finishedAt: string): LabRunCompleted {
  return { attemptId, outcome: "INTERNAL_ERROR", compileOutput: null, cases: [], startedAt, finishedAt };
}
