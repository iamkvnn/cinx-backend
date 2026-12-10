import { internalError } from "./grade.js";
import type { EnvCatalog, MachineProfile } from "./envcatalog.js";
import { MachineSetupError } from "./recipe.js";
import type { Machine } from "./labmachine.js";
import { runCheck, runScript } from "./scripts.js";
import { workDirOf, type SessionService } from "./session.js";
import type { Bundle, EnvironmentBundle, LabEnvironmentCheck, LabRunCompleted, LabRunRequested, LabStepResult } from "./types.js";

/** Grading of ENVIRONMENT labs: a learner's submit runs every check in their live machine; an instructor's check runs the whole lab on a throwaway one. */

export interface EnvJobDeps {
  sessions: Pick<SessionService, "machineOf" | "withThrowaway">;
  catalog: EnvCatalog;
  bundle: (job: LabRunRequested) => Promise<Bundle>;
  log?: (message: string) => void;
  now?: () => Date;
}

type Steps = EnvironmentBundle["steps"];

/** A Docker error that says the machine itself is gone (removed or stopped) rather than that the runner failed. */
export function machineIsGone(err: unknown): boolean {
  const e = err as { statusCode?: number; message?: string };
  return e?.statusCode === 404 || e?.statusCode === 409 || /No such container|is not running/i.test(e?.message ?? "");
}

/** Every step's check, in order (as the profile's check user: `checker` on STANDARD, root on ROOT), one at a time (a check may touch what the next one reads). A check that starts after the deadline fails unrun. */
export async function checkSteps(
  machine: Machine,
  steps: Steps,
  opts: { timeoutSec: number; messageChars: number; cwd?: string; user?: string; deadlineMs: number; now?: () => number },
): Promise<LabStepResult[]> {
  const now = opts.now ?? Date.now;
  const results: LabStepResult[] = [];
  for (const step of steps) {
    const left = opts.deadlineMs - now();
    if (left <= 0) {
      results.push({ stepId: step.id, passed: false, message: null, timeMs: 0 });
      continue;
    }
    const check = await runCheck(machine, step.checkScript, { timeoutSec: Math.min(opts.timeoutSec, Math.max(1, Math.ceil(left / 1000))), messageChars: opts.messageChars, cwd: opts.cwd, user: opts.user });
    results.push({ stepId: step.id, passed: check.passed, message: check.message, timeMs: check.timeMs });
  }
  return results;
}

/** The check phases of an instructor's check on a booted throwaway machine: setup, every check, every solve in order, every check again. */
export async function validateEnvironment(
  machine: Machine,
  bundle: EnvironmentBundle,
  opts: { catalog: EnvCatalog; workDir: string; profile?: MachineProfile; deadlineMs: number; now?: () => number },
): Promise<{ check: LabEnvironmentCheck; timedOut: boolean }> {
  const now = opts.now ?? Date.now;
  const { scripts } = opts.catalog;
  const left = () => opts.deadlineMs - now();
  const check: LabEnvironmentCheck = {
    setupOk: false,
    setupLog: null,
    setupMs: 0,
    steps: bundle.steps.map((s) => ({ stepId: s.id, before: null, beforeMessage: null, solveOk: null, solveLog: null, after: null, afterMessage: null })),
  };
  const rules = opts.catalog.profiles[opts.profile ?? bundle.environment.profile ?? "STANDARD"];
  const checkOpts = { timeoutSec: scripts.checkTimeoutSec, messageChars: scripts.messageChars, cwd: opts.workDir, user: rules.checkUser, deadlineMs: opts.deadlineMs, now };

  // only a ROOT lab has a setup script; a STANDARD machine was prepared by its recipe before it booted
  if (rules.setupScript && bundle.environment.setupScript.trim()) {
    const setup = await runScript(machine, bundle.environment.setupScript, { timeoutSec: Math.max(1, Math.min(scripts.setupTimeoutSec, Math.ceil(left() / 1000))), tailBytes: 16384, cwd: opts.workDir });
    check.setupOk = setup.ok;
    check.setupLog = setup.output || null;
    check.setupMs = setup.elapsedMs;
  } else {
    check.setupOk = true;
  }
  if (!check.setupOk) return { check, timedOut: left() <= 0 };

  (await checkSteps(machine, bundle.steps, checkOpts)).forEach((r, i) => {
    check.steps[i].before = r.passed;
    check.steps[i].beforeMessage = r.message;
  });
  for (const [i, step] of bundle.steps.entries()) {
    if (left() <= 0) break;
    const solve = await runScript(machine, step.solveScript, { timeoutSec: Math.max(1, Math.min(scripts.solveTimeoutSec, Math.ceil(left() / 1000))), tailBytes: 4096, cwd: opts.workDir, user: rules.solveUser });
    check.steps[i].solveOk = solve.ok;
    check.steps[i].solveLog = solve.output || null;
  }
  (await checkSteps(machine, bundle.steps, checkOpts)).forEach((r, i) => {
    check.steps[i].after = r.passed;
    check.steps[i].afterMessage = r.message;
  });
  return { check, timedOut: left() <= 0 };
}

/** Runs one ENVIRONMENT job. A failure of the runner itself becomes INTERNAL_ERROR; a session whose machine is gone, SESSION_GONE. */
export async function runEnvironmentJob(job: LabRunRequested, deps: EnvJobDeps): Promise<LabRunCompleted> {
  const now = deps.now ?? (() => new Date());
  const startedAt = now().toISOString();
  const done = (body: Partial<LabRunCompleted> & Pick<LabRunCompleted, "outcome">): LabRunCompleted => ({
    attemptId: job.attemptId,
    compileOutput: null,
    cases: [],
    ...body,
    startedAt,
    finishedAt: now().toISOString(),
  });
  const deadlineMs = now().getTime() + job.limits.timeLimitMs;
  try {
    if (job.purpose === "SUBMIT") {
      const machine = await deps.sessions.machineOf(job.sessionId ?? "");
      if (!machine) return done({ outcome: "SESSION_GONE" });
      const bundle = await deps.bundle(job);
      if (bundle.kind !== "ENVIRONMENT") throw new Error(`release ${job.releaseId} is not an ENVIRONMENT release`);
      const { scripts } = deps.catalog;
      try {
        const user = deps.catalog.profiles[bundle.environment.profile ?? "STANDARD"].checkUser;
        const steps = await checkSteps(machine, bundle.steps, { timeoutSec: scripts.checkTimeoutSec, messageChars: scripts.messageChars, cwd: workDirOf(bundle, deps.catalog.machine.workDir), user, deadlineMs });
        return done({ outcome: "OK", steps });
      } catch (err) {
        if (machineIsGone(err)) return done({ outcome: "SESSION_GONE" });
        throw err;
      }
    }
    const bundle = await deps.bundle(job);
    if (bundle.kind !== "ENVIRONMENT") throw new Error(`release ${job.releaseId} is not an ENVIRONMENT release`);
    try {
      const { check, timedOut } = await deps.sessions.withThrowaway(job.attemptId, bundle, (machine, workDir, profile) =>
        validateEnvironment(machine, bundle, { catalog: deps.catalog, workDir, profile, deadlineMs }),
      );
      return done({ outcome: timedOut ? "TIME_LIMIT" : "OK", environmentCheck: check });
    } catch (err) {
      // a machine that cannot be made (bad recipe, build failure, ROOT on runc) is the instructor's result, not a runner fault
      if (!(err instanceof MachineSetupError)) throw err;
      const steps = bundle.steps.map((s) => ({ stepId: s.id, before: null, beforeMessage: null, solveOk: null, solveLog: null, after: null, afterMessage: null }));
      return done({ outcome: "OK", environmentCheck: { setupOk: false, setupLog: err.message.slice(-16384), setupMs: 0, steps } });
    }
  } catch (err) {
    deps.log?.(`environment job ${job.attemptId} failed inside the runner: ${(err as Error)?.message ?? err}`);
    return internalError(job.attemptId, startedAt, now().toISOString());
  }
}
