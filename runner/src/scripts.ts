import { StringDecoder } from "node:string_decoder";
import type { Machine } from "./labmachine.js";

/** Running an instructor's script (setup, check, solve) in a machine, as root unless a user is given, under `timeout` so the whole process group dies on time. */

export interface ScriptResult {
  ok: boolean;
  timedOut: boolean;
  exitCode: number | null;
  /** stdout and stderr together, the last `tailBytes` of it. */
  output: string;
  elapsedMs: number;
}

/** The script's setup, solve and check logs are cut to their tail: the end of a failing install is what says why. */
export async function runScript(machine: Machine, script: string, opts: { timeoutSec: number; tailBytes: number; cwd?: string; user?: string }): Promise<ScriptResult> {
  const res = await machine.exec({
    cmd: ["bash", "-c", 'set -o pipefail; timeout -k 2 "$1" bash -c "$2" </dev/null 2>&1 | tail -c "$3"', "bash", String(opts.timeoutSec), script, String(opts.tailBytes)],
    user: opts.user ?? "root",
    cwd: opts.cwd,
    timeoutMs: (opts.timeoutSec + 15) * 1000,
    stdoutLimit: opts.tailBytes + 64,
    stderrLimit: 1024,
  });
  const timedOut = res.timedOut || res.exitCode === 124;
  return { ok: res.exitCode === 0, timedOut, exitCode: res.exitCode, output: res.stdout, elapsedMs: res.elapsedMs };
}

export interface StreamedScript {
  ok: boolean;
  timedOut: boolean;
  exitCode: number | null;
  /** The first `headChars` characters of stdout and stderr together, in arrival order. */
  head: string;
  elapsedMs: number;
}

/**
 * Like `runScript`, but each chunk of stdout and stderr goes to `onText` as it arrives (no `tail`, which would hold everything
 * back until the end). Chunks are decoded per stream so a multi-byte character split between two chunks stays whole.
 */
export async function runScriptStreaming(
  machine: Machine,
  script: string,
  opts: { timeoutSec: number; headChars: number; cwd?: string; user?: string; onText: (text: string) => void },
): Promise<StreamedScript> {
  const decoders = { stdout: new StringDecoder("utf8"), stderr: new StringDecoder("utf8") };
  let head = "";
  const emit = (text: string) => {
    if (!text) return;
    if (head.length < opts.headChars) head = Array.from(head + text).slice(0, opts.headChars).join("");
    opts.onText(text);
  };
  const res = await machine.exec({
    cmd: ["timeout", "-k", "2", String(opts.timeoutSec), "bash", "-c", script],
    user: opts.user ?? "root",
    cwd: opts.cwd,
    timeoutMs: (opts.timeoutSec + 15) * 1000,
    stdoutLimit: 0,
    stderrLimit: 0,
    onData: (chunk, source) => emit(decoders[source].write(chunk)),
  });
  emit(decoders.stdout.end());
  emit(decoders.stderr.end());
  const timedOut = res.timedOut || res.exitCode === 124;
  return { ok: res.exitCode === 0, timedOut, exitCode: res.exitCode, head, elapsedMs: res.elapsedMs };
}

/** Cuts a check's stdout to the learner-visible message: trimmed, at most `chars` characters (not bytes), null when empty. */
export function cutMessage(stdout: string, chars: number): string | null {
  const text = stdout.trim();
  if (!text) return null;
  const points = Array.from(text);
  return points.length <= chars ? text : points.slice(0, chars).join("");
}

export interface CheckResult {
  passed: boolean;
  message: string | null;
  timeMs: number;
}

/** One check script: passed when it exits 0 within its time limit; the message is its stdout (stderr is dropped). */
export async function runCheck(machine: Machine, script: string, opts: { timeoutSec: number; messageChars: number; cwd?: string; user?: string }): Promise<CheckResult> {
  const res = await machine.exec({
    cmd: ["timeout", "-k", "2", String(opts.timeoutSec), "bash", "-c", script],
    user: opts.user ?? "root",
    cwd: opts.cwd,
    timeoutMs: (opts.timeoutSec + 10) * 1000,
    stdoutLimit: 8192,
    stderrLimit: 1024,
  });
  const passed = res.exitCode === 0 && !res.timedOut;
  return { passed, message: cutMessage(res.stdout, opts.messageChars), timeMs: res.elapsedMs };
}
