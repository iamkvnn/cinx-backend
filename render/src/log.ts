/** One JSON object per line on stdout, which promtail ships to Loki: `ts`, `level`, `msg` and the ids a line is about. */
export type LogFields = { buildId?: string; [key: string]: unknown };
export type Log = (message: string, fields?: LogFields) => void;

type Level = "info" | "warn" | "error";

// "build abc ..." in a message also fills the field, so a plain call site carries its id too
const BUILD = /\bbuild (\S+?)[:,]?\s/;

export function line(level: Level, message: string, fields: LogFields = {}, now = new Date()): string {
  const out: Record<string, unknown> = { ts: now.toISOString(), level, msg: message };
  const buildId = fields.buildId ?? BUILD.exec(`${message} `)?.[1];
  if (buildId) out.buildId = buildId;
  for (const [key, value] of Object.entries(fields)) if (value !== undefined && !(key in out)) out[key] = value;
  return JSON.stringify(out);
}

const write = (level: Level) => (message: string, fields?: LogFields) => {
  process.stdout.write(`${line(level, message, fields)}\n`);
};

export const log: Log = write("info");
export const warn: Log = write("warn");
export const error: Log = write("error");
