/**
 * One JSON object per line on stdout, which promtail ships to Loki: `ts`, `level`, `msg` and the ids a line is about
 * (`sessionId`, `attemptId`, `labId`). `log(message)` keeps the signature every module already takes.
 */
export type LogFields = { sessionId?: string; attemptId?: string; labId?: string; [key: string]: unknown };
export type Log = (message: string, fields?: LogFields) => void;

type Level = "info" | "warn" | "error";

// "session 123 ..." / "attempt abc ..." in a message also fill the field, so older call sites carry their id too
const SESSION = /\bsession (\S+?)[:,]?\s/;
const ATTEMPT = /\battempt (\S+?)[:,]?\s/;

export function line(level: Level, message: string, fields: LogFields = {}, now = new Date()): string {
  const out: Record<string, unknown> = { ts: now.toISOString(), level, msg: message };
  const sessionId = fields.sessionId ?? SESSION.exec(`${message} `)?.[1];
  const attemptId = fields.attemptId ?? ATTEMPT.exec(`${message} `)?.[1];
  if (sessionId) out.sessionId = sessionId;
  if (attemptId) out.attemptId = attemptId;
  for (const [key, value] of Object.entries(fields)) if (value !== undefined && !(key in out)) out[key] = value;
  return JSON.stringify(out);
}

const write = (level: Level) => (message: string, fields?: LogFields) => {
  process.stdout.write(`${line(level, message, fields)}\n`);
};

/** The runner's logger: `log` for the normal flow, `warn` and `error` when something needs a look. */
export const log: Log = write("info");
export const warn: Log = write("warn");
export const error: Log = write("error");
