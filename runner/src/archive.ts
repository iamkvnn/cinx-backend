import type { IncomingMessage, ServerResponse } from "node:http";
import { posix } from "node:path";
import type { SessionService } from "./session.js";
import { NonceStore, TicketRefused, verifyTicket } from "./ticket.js";

/**
 * "Tải thư mục về" (contracts/labs/cinx-lab-session-socket.md › Archive): the session's work dir as a .tar.gz, built as the
 * learner so it holds only what they can read. One ticket, one download. Over the catalog's size it is a bare 413.
 */
export interface ArchiveDeps {
  sessions: Pick<SessionService, "view" | "touch">;
  secret: string;
  maxBytes: number;
  nonces?: NonceStore;
  log: (message: string) => void;
  timeoutSec?: number;
}

const PATH = /^\/lab-sessions\/([^/]+)\/archive$/;

const bare = (res: ServerResponse, status: number) => res.writeHead(status, { "content-length": "0" }).end();

/** The archive's file name: the work dir's own name, safe for a header. */
export function archiveName(workDir: string): string {
  const base = posix.basename(workDir).replace(/[^A-Za-z0-9._-]/g, "_") || "lab";
  return `${base}.tar.gz`;
}

export function archiveHandler(deps: ArchiveDeps) {
  const nonces = deps.nonces ?? new NonceStore();
  /** True when the request was an archive request (answered here), false to let the next handler try. */
  return (req: IncomingMessage, res: ServerResponse): boolean => {
    let url: URL;
    try {
      url = new URL(req.url ?? "", "http://runner");
    } catch {
      return false;
    }
    const match = PATH.exec(url.pathname);
    if (!match || req.method !== "GET") return false;
    const sessionId = decodeURIComponent(match[1]);
    let payload;
    try {
      payload = verifyTicket(url.searchParams.get("ticket"), deps.secret, { kind: "archive", sessionId });
    } catch (err) {
      if (!(err instanceof TicketRefused)) deps.log(`archive ticket check failed: ${(err as Error)?.message ?? err}`);
      bare(res, 401);
      return true;
    }
    if (!nonces.use(payload.n, payload.exp)) {
      bare(res, 401);
      return true;
    }
    const view = deps.sessions.view(sessionId);
    if (!view) {
      bare(res, 409);
      return true;
    }
    deps.sessions.touch(sessionId);
    void build(view.machine, view.workDir, deps).then(
      (tar) => {
        if (tar === "TOO_LARGE") return bare(res, 413);
        res.writeHead(200, {
          "content-type": "application/gzip",
          "content-length": String(tar.length),
          "content-disposition": `attachment; filename="${archiveName(view.workDir)}"`,
          "cache-control": "no-store",
        }).end(tar);
      },
      (err) => {
        deps.log(`archive of session ${sessionId} failed: ${(err as Error)?.message ?? err}`);
        bare(res, 500);
      },
    );
    return true;
  };
}

async function build(machine: { exec: SessionView["machine"]["exec"] }, workDir: string, deps: ArchiveDeps): Promise<Buffer | "TOO_LARGE"> {
  const chunks: Buffer[] = [];
  let size = 0;
  let tooLarge = false;
  const timeoutSec = deps.timeoutSec ?? 120;
  const result = await machine.exec({
    cmd: ["timeout", String(timeoutSec), "tar", "-czf", "-", "--ignore-failed-read", "-C", workDir, "."],
    user: "learner",
    timeoutMs: (timeoutSec + 5) * 1000,
    stdoutLimit: 0,
    stderrLimit: 2048,
    onData: (chunk, source) => {
      if (source !== "stdout" || tooLarge) return;
      size += chunk.length;
      if (size > deps.maxBytes) {
        tooLarge = true;
        chunks.length = 0;
        return;
      }
      chunks.push(chunk);
    },
  });
  if (tooLarge) return "TOO_LARGE";
  // tar exits 1 when files changed while it read them; the archive is still whole
  if (result.timedOut || (result.exitCode !== 0 && result.exitCode !== 1)) throw new Error(`tar exited ${result.exitCode}: ${result.stderr.slice(-300)}`);
  return Buffer.concat(chunks);
}

type SessionView = NonNullable<ReturnType<SessionService["view"]>>;
