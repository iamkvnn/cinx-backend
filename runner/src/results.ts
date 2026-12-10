import { matches } from "./compare.js";
import type { ExecResult } from "./sandbox.js";
import type { CaseStatus, Comparator, LabCaseResult } from "./types.js";
import type { RunResult } from "./sandbox.js";

export const MAX_STDOUT_BYTES = 64 * 1024;
export const MAX_STDERR_BYTES = 4096;
export const MAX_COMPILE_BYTES = 8192;

/** Cuts text to at most `maxBytes` of UTF-8 without leaving half a character. */
export function cut(text: string, maxBytes: number): string {
  const buf = Buffer.from(text, "utf8");
  if (buf.length <= maxBytes) return text;
  return buf.subarray(0, maxBytes).toString("utf8").replace(/�$/, "");
}

const MEMORY_HINT = /OutOfMemoryError|std::bad_alloc|MemoryError|heap out of memory|Cannot allocate memory/;

/** The case status a finished run earns before any comparison: limits first, then a crash. Null means it ran cleanly. */
export function limitStatus(res: Pick<ExecResult, "exitCode" | "stderr" | "timedOut" | "stdoutExceeded" | "stderrExceeded">): CaseStatus | null {
  if (res.timedOut) return "TIME_LIMIT";
  if (res.stdoutExceeded || res.stderrExceeded) return "OUTPUT_LIMIT";
  if (res.exitCode === 137 || MEMORY_HINT.test(res.stderr)) return "MEMORY_LIMIT";
  if (res.exitCode !== 0) return "RUNTIME_ERROR";
  return null;
}

const escapeRe = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

/** Moves line numbers in compiler and runtime messages back by the lines the runner put before the learner's code. */
export function shiftLines(text: string, fileName: string, offset: number): string {
  if (!offset) return text;
  const f = escapeRe(fileName);
  const back = (n: string) => String(Math.max(1, Number(n) - offset));
  return text
    .replace(new RegExp(`(${f}[:(])(\\d+)`, "g"), (_m, p: string, n: string) => p + back(n))
    .replace(new RegExp(`(${f}",\\s*line )(\\d+)`, "g"), (_m, p: string, n: string) => p + back(n));
}

/** The result of one case from its run: limits and crashes first, then (unless the purpose only collects output) the comparison. */
export function caseResult(
  caseId: string,
  res: RunResult,
  memoryKb: number,
  opts: { outputLimit: number; expected: string | null; collectOnly: boolean; comparator: Comparator; tolerance: number; fileName: string; lineOffset: number },
): LabCaseResult {
  const stdout = cut(res.stdout, Math.min(opts.outputLimit, MAX_STDOUT_BYTES));
  const stderr = cut(shiftLines(res.stderr, opts.fileName, opts.lineOffset), MAX_STDERR_BYTES);
  let status = limitStatus(res) ?? "PASSED";
  if (res.attemptExpired) status = "TIME_LIMIT";
  if (status === "PASSED" && !opts.collectOnly) {
    if (opts.expected === null) throw new Error(`case ${caseId} has no expected output`);
    status = matches(opts.comparator, res.stdout, opts.expected, opts.tolerance) ? "PASSED" : "WRONG_ANSWER";
  }
  return { caseId, status, timeMs: res.elapsedMs, memoryKb, stdout, stderr: stderr || null };
}
