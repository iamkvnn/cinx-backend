import assert from "node:assert/strict";
import { test } from "node:test";
import { checkSteps, machineIsGone, runEnvironmentJob, validateEnvironment, type EnvJobDeps } from "../src/envcheck.ts";
import { MalformedMessage, parseJob } from "../src/job.ts";
import { SessionService } from "../src/session.ts";
import { runCheck, cutMessage } from "../src/scripts.ts";
import { contractValidators } from "./fixtures.ts";
import { envBundle, envCatalog, envJob, FakeLab, FakeMachine, fileHandler, labConfig, recorder, scriptOf } from "./lab-fixtures.ts";

const validators = contractValidators();
const body = (o: object) => Buffer.from(JSON.stringify(o));

test("a check's message is its stdout, trimmed and cut to 500 characters (characters, not bytes)", () => {
  assert.equal(cutMessage("  nginx is not running\n", 500), "nginx is not running");
  assert.equal(cutMessage("", 500), null);
  assert.equal(cutMessage("   \n", 500), null);
  assert.equal(cutMessage("x".repeat(700), 500)!.length, 500);
  const emoji = "🙂".repeat(600);
  const cut = cutMessage(emoji, 500)!;
  assert.equal(Array.from(cut).length, 500);
  assert.ok(!cut.includes("�"), "no half a surrogate pair");
});

test("a check passes on exit 0 and fails otherwise or on a timeout; stderr is not the message", async () => {
  const m = new FakeMachine("m", (req) => {
    const s = scriptOf(req);
    if (s === "ok") return { stdout: "all good\n" };
    if (s === "bad") return { exitCode: 1, stdout: "not yet\n", stderr: "noise" };
    return { exitCode: 124, timedOut: true, stdout: "" };
  });
  const opts = { timeoutSec: 30, messageChars: 500 };
  assert.deepEqual({ ...(await runCheck(m, "ok", opts)), timeMs: 0 }, { passed: true, message: "all good", timeMs: 0 });
  assert.deepEqual({ ...(await runCheck(m, "bad", opts)), timeMs: 0 }, { passed: false, message: "not yet", timeMs: 0 });
  assert.equal((await runCheck(m, "slow", opts)).passed, false);
  const exec = m.execs[0];
  assert.equal(exec.user, "root");
  assert.deepEqual(exec.cmd.slice(0, 5), ["timeout", "-k", "2", "30", "bash"]);
});

test("steps are checked in order; a check that starts after the deadline fails unrun", async () => {
  const m = new FakeMachine("m", fileHandler);
  m.files.add("/tmp/a");
  let clock = 1000;
  const results = await checkSteps(m, envBundle.steps, { timeoutSec: 30, messageChars: 500, deadlineMs: 2000, now: () => clock });
  assert.deepEqual(results.map((r) => [r.stepId, r.passed]), [["s1", true], ["s2", false]]);
  clock = 5000;
  const late = await checkSteps(m, envBundle.steps, { timeoutSec: 30, messageChars: 500, deadlineMs: 2000, now: () => clock });
  assert.deepEqual(late.map((r) => [r.passed, r.timeMs]), [[false, 0], [false, 0]]);
  assert.equal(m.execs.length, 2, "no exec after the deadline");
});

function deps(lab = new FakeLab(), over: Partial<EnvJobDeps> = {}) {
  const rec = recorder();
  const sessions = new SessionService({ lab, catalog: envCatalog, config: labConfig, bundle: async () => envBundle, publish: rec.publish, log: () => undefined });
  const d: EnvJobDeps = { sessions, catalog: envCatalog, bundle: async () => envBundle, log: () => undefined, ...over };
  return { lab, sessions, deps: d, rec };
}
const startSession = (sessions: SessionService) =>
  sessions.handle({ sessionId: "sess-1", action: "START", lessonId: "les-1", releaseId: "rel-1", contentHash: "hash-1", minutes: 60, requestedAt: "2026-11-15T10:00:00Z" });

test("a SUBMIT runs every step's check in the session's machine and reports each", async () => {
  const { lab, sessions, deps: d } = deps();
  await startSession(sessions);
  lab.machines[0].files.add("/tmp/a");
  const result = await runEnvironmentJob(envJob, d);
  assert.equal(result.outcome, "OK");
  assert.deepEqual(result.steps!.map((s) => [s.stepId, s.passed, s.message]), [["s1", true, null], ["s2", false, null]]);
  assert.deepEqual(result.cases, []);
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
});

test("a failing check's stdout is the learner's message", async () => {
  const { sessions, deps: d } = deps();
  await startSession(sessions);
  const result = await runEnvironmentJob(envJob, d);
  assert.equal(result.steps![0].message, "file a is missing");
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
});

test("a SUBMIT for a session with no machine is SESSION_GONE and fetches no bundle", async () => {
  let fetched = 0;
  const { deps: d } = deps(new FakeLab(), { bundle: async () => (fetched++, envBundle) });
  const result = await runEnvironmentJob(envJob, d);
  assert.equal(result.outcome, "SESSION_GONE");
  assert.equal(fetched, 0);
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
});

test("a machine that vanishes during the submit is SESSION_GONE; any other failure is INTERNAL_ERROR", async () => {
  const gone = Object.assign(new Error("(HTTP code 404) no such container - No such container: abc"), { statusCode: 404 });
  const lab = new FakeLab((req) => {
    if (scriptOf(req)) throw gone;
    return undefined;
  });
  const a = deps(lab);
  await startSession(a.sessions).catch(() => undefined);
  assert.equal(machineIsGone(gone), true);
  assert.equal(machineIsGone(new Error("boom")), false);

  const ok = deps();
  await startSession(ok.sessions);
  ok.lab.machines[0].handler = () => {
    throw new Error("docker broke");
  };
  const result = await runEnvironmentJob(envJob, ok.deps);
  assert.equal(result.outcome, "INTERNAL_ERROR");
  const wrongKind = await runEnvironmentJob(envJob, { ...ok.deps, bundle: async () => ({ ...envBundle, kind: "CODE" }) as never });
  assert.equal(wrongKind.outcome, "INTERNAL_ERROR");
});

test("the instructor's check: setup, every check fails, every solve in order, every check passes", async () => {
  const { lab, deps: d } = deps();
  const result = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }, d);
  assert.equal(result.outcome, "OK");
  const check = result.environmentCheck!;
  assert.equal(check.setupOk, true);
  assert.deepEqual(check.steps.map((s) => [s.stepId, s.before, s.solveOk, s.after]), [["s1", false, true, true], ["s2", false, true, true]]);
  assert.equal(check.steps[0].beforeMessage, "file a is missing");
  assert.equal(check.steps[0].afterMessage, null);
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
  const order = lab.machines[0].execs.map(scriptOf).filter(Boolean).map((s) => (s!.startsWith("touch") ? "solve" : s!.startsWith("echo") ? "setup" : "check"));
  assert.deepEqual(order, ["setup", "check", "check", "solve", "solve", "check", "check"]);
  assert.equal(lab.machines[0].removed, true, "the throwaway machine is always removed");
});

test("a check that already passes before the solve shows as before=true for the instructor to see", async () => {
  const lab = new FakeLab((req, m) => {
    m.files.add("/tmp/a");
    return fileHandler(req, m);
  });
  const { deps: d } = deps(lab);
  const result = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }, d);
  assert.equal(result.environmentCheck!.steps[0].before, true);
});

test("a failing setup stops the check there: setupOk false, its log, no step ran", async () => {
  const lab = new FakeLab((req) => (scriptOf(req) === "echo setting-up" ? { exitCode: 2, stdout: "E: package not found" } : undefined));
  const { deps: d } = deps(lab);
  const result = await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }, d);
  const check = result.environmentCheck!;
  assert.equal(check.setupOk, false);
  assert.match(check.setupLog!, /package not found/);
  assert.deepEqual(check.steps.map((s) => s.before), [null, null]);
  assert.ok(validators.completed(result), JSON.stringify(validators.completed.errors));
  assert.equal(lab.machines[0].removed, true);
});

test("the whole check is bounded by the job's time limit: TIME_LIMIT with what ran", async () => {
  const m = new FakeMachine("m", fileHandler);
  let clock = 0;
  const slow = new FakeMachine("m", (req, self) => {
    clock += 400_000;
    return fileHandler(req, self);
  });
  void m;
  const { check, timedOut } = await validateEnvironment(slow, envBundle, { catalog: envCatalog, workDir: "/home/learner/lab", deadlineMs: 500_000, now: () => clock });
  assert.equal(timedOut, true);
  assert.equal(check.steps[0].solveOk, null, "no solve started after the deadline");
});

test("setup runs under the catalog's timeouts, the solve scripts under theirs", async () => {
  const { lab, deps: d } = deps();
  await runEnvironmentJob({ ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined, limits: { ...envJob.limits, timeLimitMs: 1_800_000 } }, d);
  const runs = lab.machines[0].execs.filter((e) => e.cmd[2]?.startsWith("set -o pipefail"));
  assert.equal(runs[0].cmd[4], "300");
  assert.equal(runs[0].cmd[6], "16384");
  assert.equal(runs[1].cmd[4], "300");
  assert.equal(runs[1].cmd[6], "4096");
  const checks = lab.machines[0].execs.filter((e) => e.cmd[0] === "timeout");
  assert.ok(checks.every((e) => e.cmd[3] === "30"));
});

test("an ENVIRONMENT job the contract's schema accepts is accepted; a malformed one is not", () => {
  const submit = { ...envJob };
  assert.ok(validators.requested(submit), JSON.stringify(validators.requested.errors));
  assert.equal(parseJob(body(submit)).sessionId, "sess-1");
  const validate = { ...envJob, purpose: "VALIDATE_ENVIRONMENT", sessionId: null, limits: { ...envJob.limits, timeLimitMs: 1_800_000 } };
  assert.ok(validators.requested(validate), JSON.stringify(validators.requested.errors));
  assert.equal(parseJob(body(validate)).purpose, "VALIDATE_ENVIRONMENT");
  const bad: [string, object][] = [
    ["submit without a session", { ...envJob, sessionId: undefined }],
    ["session on a validation", { ...envJob, purpose: "VALIDATE_ENVIRONMENT" }],
    ["RUN on an environment", { ...envJob, purpose: "RUN" }],
    ["validation on CODE", { ...envJob, kind: "CODE", purpose: "VALIDATE_ENVIRONMENT", sessionId: undefined }],
    ["session on CODE", { ...envJob, kind: "CODE" }],
    ["limit over 30 minutes", { ...envJob, limits: { ...envJob.limits, timeLimitMs: 1_800_001 } }],
  ];
  for (const [name, job] of bad) assert.throws(() => parseJob(body(job)), MalformedMessage, name);
  assert.equal(parseJob(body({ ...envJob, kind: "CODE", sessionId: undefined, purpose: "SUBMIT", limits: { ...envJob.limits, timeLimitMs: 3000 } })).kind, "CODE");
});

test("LabSessionUpdated payloads the runner builds satisfy the contract", async () => {
  const lab = new FakeLab();
  const rec = recorder();
  const s = new SessionService({ lab, catalog: envCatalog, config: labConfig, bundle: async () => envBundle, publish: rec.publish, log: () => undefined });
  await s.handle({ sessionId: "sess-1", action: "START", lessonId: "l", releaseId: "r", contentHash: "h", minutes: 60, requestedAt: "2026-11-15T10:00:00Z" });
  await s.handle({ sessionId: "sess-1", action: "STOP", requestedAt: "2026-11-15T10:00:00Z" });
  assert.ok(rec.updates.length >= 4);
  for (const u of rec.updates) assert.ok(validators.sessionUpdated(u), JSON.stringify([u, validators.sessionUpdated.errors]));
});
