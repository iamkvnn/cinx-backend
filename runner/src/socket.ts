import type { IncomingMessage, Server } from "node:http";
import type { Duplex } from "node:stream";
import { StringDecoder } from "node:string_decoder";
import { WebSocketServer, type WebSocket } from "ws";
import { runFsOperation, type FsRequest, type FsResult } from "./files.js";
import type { EndReason, SessionService } from "./session.js";
import { NonceStore, TicketRefused, verifyTicket } from "./ticket.js";
import type { Terminal } from "./labmachine.js";
import type { EnvCatalog } from "./envcatalog.js";
import { runScriptStreaming } from "./scripts.js";

/** The terminal and file socket of a session (contracts/labs/cinx-lab-session-socket.md): one WebSocket, JSON text frames, a ticket checked before the upgrade. */

export type Frame =
  | { t: "in"; term: number; d: string }
  | { t: "resize"; term: number; cols: number; rows: number }
  | { t: "term.open"; term: number; cols: number; rows: number }
  | { t: "term.close"; term: number }
  | { t: "ping" }
  | { t: "fs"; id: string; req: FsRequest }
  | { t: "exec"; id: string; term: number; script: string; label: string };

const MAX_INPUT_CHARS = 64 * 1024;
const FS_OPS = ["list", "read", "write", "mkdir", "rename", "delete"] as const;
const MAX_FS_IN_FLIGHT = 8;
const HEARTBEAT_MS = 30_000;
const MAX_SCRIPT_BYTES = 32 * 1024;
const MAX_LABEL_CHARS = 200;
const EXEC_OUTPUT_CHARS = 500;
// what the terminal shows of a script's output while it runs: the first 256 KB, then a note
const EXEC_STREAM_CHARS = 256 * 1024;
// a frame names its shell 1..TERM_IDS; the catalog's machine.maxTerminals caps how many are open at once
const TERM_IDS = 9;

/** A frame's shell: absent means 1, so a page that knows one shell keeps working; anything else invalid is null. */
function termOf(raw: Record<string, unknown>): number | null {
  if (raw.term === undefined) return 1;
  return Number.isInteger(raw.term) && (raw.term as number) >= 1 && (raw.term as number) <= TERM_IDS ? (raw.term as number) : null;
}

const sizeOk = (cols: unknown, rows: unknown) =>
  Number.isInteger(cols) && Number.isInteger(rows) && (cols as number) >= 1 && (cols as number) <= 500 && (rows as number) >= 1 && (rows as number) <= 200;

/** A browser frame, or null when it is not one of the contract's (such frames are ignored). */
export function parseFrame(text: string): Frame | null {
  let raw: Record<string, unknown>;
  try {
    const parsed: unknown = JSON.parse(text);
    if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) return null;
    raw = parsed as Record<string, unknown>;
  } catch {
    return null;
  }
  const term = termOf(raw);
  if (term === null) return null;
  switch (raw.t) {
    case "in":
      return typeof raw.d === "string" && raw.d.length <= MAX_INPUT_CHARS ? { t: "in", term, d: raw.d } : null;
    case "resize":
      return sizeOk(raw.cols, raw.rows) ? { t: "resize", term, cols: raw.cols as number, rows: raw.rows as number } : null;
    case "term.open":
      if (raw.term === undefined) return null;
      return sizeOk(raw.cols, raw.rows) ? { t: "term.open", term, cols: raw.cols as number, rows: raw.rows as number } : { t: "term.open", term, cols: 80, rows: 24 };
    case "term.close":
      return raw.term === undefined ? null : { t: "term.close", term };
    case "ping":
      return { t: "ping" };
    case "fs": {
      if (typeof raw.id !== "string" || raw.id.length === 0 || raw.id.length > 100) return null;
      const op = FS_OPS.find((o) => o === raw.op);
      if (!op || typeof raw.path !== "string") return null;
      if (op === "write") return typeof raw.content === "string" ? { t: "fs", id: raw.id, req: { op, path: raw.path, content: raw.content } } : null;
      if (op === "rename") return typeof raw.to === "string" ? { t: "fs", id: raw.id, req: { op, path: raw.path, to: raw.to } } : null;
      return { t: "fs", id: raw.id, req: { op, path: raw.path } };
    }
    case "exec": {
      if (typeof raw.id !== "string" || raw.id.length === 0 || raw.id.length > 100) return null;
      if (typeof raw.script !== "string" || typeof raw.label !== "string") return null;
      // control characters would let a label write escape sequences into the terminal
      return { t: "exec", id: raw.id, term, script: raw.script, label: Array.from(raw.label.replace(/[\u0000-\u001f\u007f-\u009f]/g, " ")).slice(0, MAX_LABEL_CHARS).join("") };
    }
    default:
      return null;
  }
}

interface Shell {
  terminal: Terminal | null;
  early: string[];
  earlySize: { cols: number; rows: number } | null;
  closed: boolean;
}

/** The reply frame of a file operation. */
export function fsReply(id: string, result: FsResult) {
  return { t: "fs", id, ...result };
}

const refuse = (socket: Duplex, status: string) => {
  // end(), not destroy(): the answer must reach the client before the connection goes
  socket.end(`HTTP/1.1 ${status}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
};

export interface SocketDeps {
  sessions: Pick<SessionService, "view" | "endedReason" | "touch" | "socketOpened" | "socketClosed" | "onEnded">;
  catalog: Pick<EnvCatalog, "scripts" | "machine">;
  secret: string;
  nonces?: NonceStore;
  log: (message: string) => void;
}

/** Accepts upgrades on `/lab-sessions/{id}/socket?ticket=` and runs a terminal and the file operations on each socket. */
export class SocketHub {
  private readonly wss = new WebSocketServer({ noServer: true, maxPayload: 8 * 1024 * 1024, perMessageDeflate: false });
  private readonly nonces: NonceStore;
  private readonly open = new Map<string, Set<WebSocket>>();
  private heartbeat: NodeJS.Timeout | null = null;

  constructor(private readonly deps: SocketDeps) {
    this.nonces = deps.nonces ?? new NonceStore();
    deps.sessions.onEnded((id, reason) => this.sessionEnded(id, reason));
  }

  attach(server: Server) {
    server.on("upgrade", (req, socket, head) => this.upgrade(req, socket, head));
    this.heartbeat = setInterval(() => this.beat(), HEARTBEAT_MS);
    this.heartbeat.unref();
  }

  close() {
    if (this.heartbeat) clearInterval(this.heartbeat);
    for (const set of this.open.values()) for (const ws of set) ws.close(1001);
  }

  /** 401 for a ticket that does not verify (bare, before the upgrade), 404 for a path or a session that does not exist. */
  upgrade(req: IncomingMessage, socket: Duplex, head: Buffer) {
    socket.on("error", () => undefined);
    let url: URL;
    try {
      url = new URL(req.url ?? "", "http://runner");
    } catch {
      return refuse(socket, "400 Bad Request");
    }
    const match = /^\/lab-sessions\/([^/]+)\/socket$/.exec(url.pathname);
    if (!match) return refuse(socket, "404 Not Found");
    const sessionId = decodeURIComponent(match[1]);
    let payload;
    try {
      payload = verifyTicket(url.searchParams.get("ticket"), this.deps.secret, { kind: "socket", sessionId });
    } catch (err) {
      if (!(err instanceof TicketRefused)) this.deps.log(`ticket check failed: ${(err as Error)?.message ?? err}`);
      return refuse(socket, "401 Unauthorized");
    }
    const view = this.deps.sessions.view(sessionId);
    const ended = view ? null : this.deps.sessions.endedReason(sessionId);
    if (!view && !ended) return refuse(socket, "404 Not Found");
    if (!this.nonces.use(payload.n, payload.exp)) return refuse(socket, "401 Unauthorized");
    this.wss.handleUpgrade(req, socket, head, (ws) => {
      if (!view) {
        ws.send(JSON.stringify({ t: "session", status: "ENDED", expiresAt: ended!.expiresAt, endReason: ended!.reason }));
        return ws.close(1000);
      }
      this.connection(ws, sessionId);
    });
  }

  private connection(ws: WebSocket, sessionId: string) {
    const { sessions, log } = this.deps;
    const view = sessions.view(sessionId);
    if (!view) return ws.close(1000);
    sessions.socketOpened(sessionId);
    let set = this.open.get(sessionId);
    if (!set) this.open.set(sessionId, (set = new Set()));
    set.add(ws);
    const send = (frame: object) => {
      if (ws.readyState === ws.OPEN) ws.send(JSON.stringify(frame));
    };
    send({ t: "session", status: "READY", expiresAt: view.expiresAt, endReason: null });

    let closed = false;
    // each shell keeps the keys and the size sent before it is up and replays them, so the first command is never lost
    const shells = new Map<number, Shell>();
    // every terminal this socket opened, closed with the socket even after its shell exited
    const opened = new Set<Terminal>();
    const openShell = (id: number, cols: number, rows: number): Promise<boolean> => {
      const shell: Shell = { terminal: null, early: [], earlySize: null, closed: false };
      shells.set(id, shell);
      const decoder = new StringDecoder("utf8");
      return view.machine
        .openTerminal({ user: "learner", cwd: view.workDir, cols, rows })
        .then((term) => {
          if (closed || shell.closed) {
            term.close();
            return false;
          }
          shell.terminal = term;
          opened.add(term);
          if (shell.earlySize) term.resize(shell.earlySize.cols, shell.earlySize.rows);
          for (const d of shell.early.splice(0)) term.write(d);
          term.onData((chunk) => {
            const text = decoder.write(chunk);
            if (text) send({ t: "out", term: id, d: text });
          });
          term.onClose(() => {
            if (shells.get(id) === shell) shells.delete(id);
            send({ t: "exit", term: id });
          });
          return true;
        })
        .catch((err) => {
          log(`terminal ${id} of session ${sessionId} could not open: ${err?.message ?? err}`);
          if (shells.get(id) === shell) shells.delete(id);
          send({ t: "exit", term: id });
          return false;
        });
    };
    void openShell(1, 80, 24);

    let alive = true;
    ws.on("pong", () => (alive = true));
    (ws as WebSocket & { beat?: () => void }).beat = () => {
      if (!alive) return ws.terminate();
      alive = false;
      ws.ping();
    };

    let inFlight = 0;
    let execRunning = false;
    const runExec = async (frame: Extract<Frame, { t: "exec" }>) => {
      const fail = (error: string) => send({ t: "exec", id: frame.id, error });
      if (view.purpose !== "AUTHOR") return fail("FORBIDDEN");
      if (Buffer.byteLength(frame.script, "utf8") > MAX_SCRIPT_BYTES) return fail("TOO_LARGE");
      if (execRunning) return fail("BUSY");
      execRunning = true;
      sessions.touch(sessionId);
      const out = (d: string) => send({ t: "out", term: frame.term, d });
      out(`\r\n\x1b[1;35m▶ ${frame.label}\x1b[0m\r\n`);
      try {
        const timeoutSec = this.deps.catalog.scripts.solveTimeoutSec;
        // the terminal wants CRLF; a CR at the end of one chunk may pair with the LF that opens the next
        let lastCr = false;
        let atLineStart = true;
        let sent = 0;
        let truncated = false;
        const onText = (text: string) => {
          if (truncated) return;
          let chunk = text;
          if (sent + chunk.length > EXEC_STREAM_CHARS) {
            chunk = chunk.slice(0, Math.max(0, EXEC_STREAM_CHARS - sent));
            truncated = true;
          }
          sent += chunk.length;
          if (chunk) {
            const lf = lastCr && chunk.startsWith("\n");
            lastCr = chunk.endsWith("\r");
            atLineStart = chunk.endsWith("\n");
            out((lf ? "\n" : "") + (lf ? chunk.slice(1) : chunk).replace(/\r?\n/g, "\r\n"));
          }
          if (truncated) {
            out(`${atLineStart ? "" : "\r\n"}\x1b[33m… output cut here, the script keeps running\x1b[0m\r\n`);
            atLineStart = true;
          }
        };
        const res = await runScriptStreaming(view.machine, frame.script, { timeoutSec, headChars: EXEC_OUTPUT_CHARS, cwd: view.workDir, user: view.profile === "ROOT" ? "root" : "learner", onText });
        const seconds = (res.elapsedMs / 1000).toFixed(1);
        const ok = res.exitCode === 0 && !res.timedOut;
        const status = res.timedOut ? `timed out after ${timeoutSec}s` : `exit ${res.exitCode ?? "?"} · ${seconds}s`;
        out(`${atLineStart ? "" : "\r\n"}\x1b[${ok ? 32 : 31}m${status}\x1b[0m\r\n`);
        if (res.timedOut) return fail("TIMEOUT");
        send({ t: "exec", id: frame.id, exitCode: res.exitCode, timeMs: res.elapsedMs, output: res.head });
      } catch (err) {
        log(`exec of session ${sessionId} failed: ${(err as Error)?.message ?? err}`);
        send({ t: "out", term: frame.term, d: "\x1b[31mthe script could not run\x1b[0m\r\n" });
        fail("FAILED");
      } finally {
        execRunning = false;
        sessions.touch(sessionId);
      }
    };
    ws.on("message", (data, isBinary) => {
      if (isBinary) return;
      const frame = parseFrame(data.toString());
      if (!frame) return;
      switch (frame.t) {
        case "ping":
          return sessions.touch(sessionId);
        case "in": {
          sessions.touch(sessionId);
          const shell = shells.get(frame.term);
          if (!shell) return;
          if (shell.terminal) return shell.terminal.write(frame.d);
          if (shell.early.join("").length + frame.d.length <= MAX_INPUT_CHARS) shell.early.push(frame.d);
          return;
        }
        case "resize": {
          const shell = shells.get(frame.term);
          if (!shell) return;
          if (shell.terminal) return shell.terminal.resize(frame.cols, frame.rows);
          shell.earlySize = { cols: frame.cols, rows: frame.rows };
          return;
        }
        case "term.open": {
          sessions.touch(sessionId);
          const reply = (ok: boolean, error?: string) => send({ t: "term.open", term: frame.term, ok, ...(error ? { error } : {}) });
          if (shells.has(frame.term)) return reply(false, "OPEN");
          if (frame.term > this.deps.catalog.machine.maxTerminals || shells.size >= this.deps.catalog.machine.maxTerminals) return reply(false, "LIMIT");
          return void openShell(frame.term, frame.cols, frame.rows).then((ok) => reply(ok, ok ? undefined : "FAILED"));
        }
        case "term.close": {
          const shell = shells.get(frame.term);
          if (!shell) return;
          shell.closed = true;
          shells.delete(frame.term);
          // the shell's onClose sends exit; one that never came up gets it here
          if (shell.terminal) shell.terminal.close();
          else send({ t: "exit", term: frame.term });
          return;
        }
        case "exec":
          return void runExec(frame);
        case "fs": {
          if (frame.req.op !== "list" && frame.req.op !== "read") sessions.touch(sessionId);
          if (inFlight >= MAX_FS_IN_FLIGHT) return send(fsReply(frame.id, { ok: false, error: "FAILED" }));
          inFlight++;
          void runFsOperation(view.machine, frame.req)
            .then((result) => send(fsReply(frame.id, result)))
            .finally(() => inFlight--);
        }
      }
    });
    ws.on("error", () => undefined);
    ws.on("close", () => {
      closed = true;
      set.delete(ws);
      if (set.size === 0) this.open.delete(sessionId);
      sessions.socketClosed(sessionId);
      for (const term of opened) term.close();
      shells.clear();
    });
  }

  private sessionEnded(id: string, reason: EndReason) {
    const set = this.open.get(id);
    if (!set) return;
    const ended = this.deps.sessions.endedReason(id);
    for (const ws of set) {
      if (ws.readyState === ws.OPEN) ws.send(JSON.stringify({ t: "session", status: "ENDED", expiresAt: ended?.expiresAt ?? null, endReason: reason }));
      ws.close(1000);
    }
  }

  private beat() {
    for (const set of this.open.values()) for (const ws of set) (ws as WebSocket & { beat?: () => void }).beat?.();
  }
}
