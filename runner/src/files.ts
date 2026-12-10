import { posix } from "node:path";
import type { Machine } from "./labmachine.js";

/** The file operations of the socket (contracts/labs/cinx-lab-session-socket.md): shell tools run as `learner`, so the machine's own permissions apply. */

export const FS_ROOT = "/home/learner";
export const MAX_FILE_BYTES = 1024 * 1024;
const MAX_LIST_ENTRIES = 5000;

export type FsErrorCode = "NOT_FOUND" | "DENIED" | "TOO_LARGE" | "BINARY" | "OUTSIDE" | "FAILED";

export class FsFailure extends Error {
  constructor(readonly code: FsErrorCode) {
    super(code);
  }
}

export type FsRequest =
  | { op: "list" | "read" | "mkdir" | "delete"; path: string }
  | { op: "write"; path: string; content: string }
  | { op: "rename"; path: string; to: string };

export interface FsEntry {
  name: string;
  dir: boolean;
  size: number;
  writable: boolean;
}

export type FsResult = { ok: true; entries?: FsEntry[]; content?: string; writable?: boolean } | { ok: false; error: FsErrorCode };

/**
 * A path the browser sent, normalised (`.`, `..` and doubled slashes resolved, no trailing slash). It must be absolute and
 * land on /home/learner or under it, else OUTSIDE. The check is lexical: a symlink inside the tree is not followed here,
 * and the learner can read what the machine lets them read anyway.
 */
export function normalisePath(path: unknown): string {
  if (typeof path !== "string" || path.length === 0 || path.length > 4096 || path.includes("\0") || !path.startsWith("/")) throw new FsFailure("OUTSIDE");
  const clean = posix.normalize(path).replace(/(.)\/+$/, "$1");
  if (clean !== FS_ROOT && !clean.startsWith(`${FS_ROOT}/`)) throw new FsFailure("OUTSIDE");
  return clean;
}

const NOT_FOUND = 10;
const DENIED = 11;
const TOO_LARGE = 12;
const BINARY = 13;
const FAILED = 15;

const SCRIPTS = {
  list: `d=$1
[ -e "$d" ] || exit ${NOT_FOUND}
[ -d "$d" ] || exit ${FAILED}
[ -r "$d" ] && [ -x "$d" ] || exit ${DENIED}
find "$d" -mindepth 1 -maxdepth 1 \\( -writable -printf 'w\\t' -o -printf 'r\\t' \\) -printf '%Y\\t%s\\t%f\\0'`,
  read: `f=$1
[ -e "$f" ] || exit ${NOT_FOUND}
[ -f "$f" ] || exit ${FAILED}
[ -r "$f" ] || exit ${DENIED}
[ "$(stat -c %s "$f")" -le ${MAX_FILE_BYTES} ] || exit ${TOO_LARGE}
[ "$(head -c 8192 "$f" | tr -d '\\000' | wc -c)" = "$(head -c 8192 "$f" | wc -c)" ] || exit ${BINARY}
iconv -f UTF-8 -t UTF-8 "$f" >/dev/null 2>&1 || exit ${BINARY}
if [ -w "$f" ]; then printf 'w\\n'; else printf 'r\\n'; fi
cat -- "$f"`,
  write: `f=$1
d=$(dirname -- "$f")
[ -d "$d" ] || exit ${NOT_FOUND}
if [ -e "$f" ]; then
  [ -f "$f" ] || exit ${FAILED}
  [ -w "$f" ] || exit ${DENIED}
else
  [ -w "$d" ] && [ -x "$d" ] || exit ${DENIED}
fi
cat > "$f"`,
  mkdir: `if [ -e "$1" ]; then [ -d "$1" ] && exit 0; exit ${FAILED}; fi
mkdir -p -- "$1"`,
  rename: `[ -e "$1" ] || [ -L "$1" ] || exit ${NOT_FOUND}
mv -T -- "$1" "$2"`,
  delete: `[ -e "$1" ] || [ -L "$1" ] || exit ${NOT_FOUND}
rm -rf -- "$1"`,
} as const;

/** The error code a failed script maps to: its own exit codes first, then what the tool said. */
export function errorOf(exitCode: number | null, stderr: string, timedOut: boolean): FsErrorCode {
  if (timedOut) return "FAILED";
  if (exitCode === NOT_FOUND) return "NOT_FOUND";
  if (exitCode === DENIED) return "DENIED";
  if (exitCode === TOO_LARGE) return "TOO_LARGE";
  if (exitCode === BINARY) return "BINARY";
  if (/Permission denied|Operation not permitted/i.test(stderr)) return "DENIED";
  if (/No such file or directory/i.test(stderr)) return "NOT_FOUND";
  return "FAILED";
}

/** Parses `find -printf 'w\t%Y\t%s\t%f\0'` records. */
export function parseEntries(out: string): FsEntry[] {
  const entries: FsEntry[] = [];
  for (const record of out.split("\0")) {
    if (!record) continue;
    const parts = record.split("\t");
    if (parts.length < 4) continue;
    const [mode, type, size, ...name] = parts;
    entries.push({ name: name.join("\t"), dir: type === "d", size: Number(size) || 0, writable: mode === "w" });
    if (entries.length >= MAX_LIST_ENTRIES) break;
  }
  return entries.sort((a, b) => Number(b.dir) - Number(a.dir) || a.name.localeCompare(b.name));
}

/** Runs one file operation in the machine. Never throws: a failure is `{ok:false, error}`. */
export async function runFsOperation(machine: Machine, req: FsRequest): Promise<FsResult> {
  try {
    const path = normalisePath(req.path);
    const args = [path];
    if (req.op === "rename") args.push(normalisePath(req.to));
    if ((req.op === "delete" || req.op === "rename") && path === FS_ROOT) throw new FsFailure("OUTSIDE");
    if (req.op === "write" && Buffer.byteLength(req.content) > MAX_FILE_BYTES) throw new FsFailure("TOO_LARGE");
    const res = await machine.exec({
      cmd: ["timeout", "-k", "1", "10", "bash", "-c", SCRIPTS[req.op], "bash", ...args],
      user: "learner",
      stdin: req.op === "write" ? req.content : undefined,
      timeoutMs: 15_000,
      stdoutLimit: req.op === "read" ? MAX_FILE_BYTES + 16 : 1024 * 1024,
      stderrLimit: 2048,
    });
    if (res.exitCode !== 0) return { ok: false, error: errorOf(res.exitCode, res.stderr, res.timedOut) };
    if (req.op === "list") return { ok: true, entries: parseEntries(res.stdout) };
    if (req.op === "read") return { ok: true, content: res.stdout.slice(2), writable: res.stdout.startsWith("w") };
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err instanceof FsFailure ? err.code : "FAILED" };
  }
}
