import assert from "node:assert/strict";
import { test } from "node:test";
import { line } from "../src/log.ts";
import { countSessionsWith, failures, registry, runSeconds } from "../src/metrics.ts";

test("a log line is one JSON object with the ids it is about", () => {
  const out = JSON.parse(line("info", "session s-42 failed to start: boom", { labId: "lr-7" }, new Date("2026-11-16T09:00:00Z")));
  assert.deepEqual(out, { ts: "2026-11-16T09:00:00.000Z", level: "info", msg: "session s-42 failed to start: boom", sessionId: "s-42", labId: "lr-7" });
});

test("an id given as a field wins over one read from the message", () => {
  const out = JSON.parse(line("warn", "attempt a1 took long", { attemptId: "a2" }));
  assert.equal(out.attemptId, "a2");
  assert.equal(out.level, "warn");
});

test("a line without ids carries none", () => {
  assert.deepEqual(Object.keys(JSON.parse(line("info", "runner listening on :8094"))), ["ts", "level", "msg"]);
});

test("the sessions gauge reads the machines held at scrape time", async () => {
  let rows = [{ state: "ready", purpose: "LEARN", n: 2 }, { state: "starting", purpose: "AUTHOR", n: 1 }];
  countSessionsWith(() => rows);
  let text = await registry.metrics();
  assert.match(text, /cinx_lab_sessions\{state="ready",purpose="LEARN"\} 2/);
  assert.match(text, /cinx_lab_sessions\{state="starting",purpose="AUTHOR"\} 1/);

  rows = [];
  text = await registry.metrics();
  assert.doesNotMatch(text, /cinx_lab_sessions\{/);
});

test("the lab series are exposed with fixed labels only", async () => {
  runSeconds.observe({ kind: "CODE", outcome: "OK" }, 1.5);
  failures.inc({ reason: "session_boot" });
  const text = await registry.metrics();
  for (const name of ["cinx_lab_session_start_seconds", "cinx_lab_recipe_build_seconds", "cinx_lab_recipe_cache_total", "cinx_lab_check_seconds",
    "cinx_lab_run_seconds", "cinx_lab_failures_total", "cinx_runner_process_cpu_seconds_total"]) {
    assert.match(text, new RegExp(`# TYPE ${name} `), name);
  }
  assert.match(text, /cinx_lab_run_seconds_count\{kind="CODE",outcome="OK"\} 1/);
  assert.match(text, /cinx_lab_failures_total\{reason="session_boot"\} 1/);
});
