import { internalError, gradeAttempt, type GradeDeps } from "./grade.js";
import { fetchBundle } from "./internal.js";
import { gradeProject } from "./project.js";
import type { Stack } from "./stacks.js";
import { PURPOSES, type Bundle, type LabRunCompleted, type LabRunRequested } from "./types.js";

/** A message that is not a LabRunRequested v1; it goes to the dead-letter queue, never back to the queue. */
export class MalformedMessage extends Error {}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const nonEmpty = (v: unknown): v is string => typeof v === "string" && v.length > 0;

/** Parses and checks a job body against LabRunRequestedPayload (no extra fields, ranges as in the contract). */
export function parseJob(content: Buffer): LabRunRequested {
  let raw: unknown;
  try {
    raw = JSON.parse(content.toString("utf8"));
  } catch {
    throw new MalformedMessage("body is not JSON");
  }
  if (!isObject(raw)) throw new MalformedMessage("body is not an object");
  const allowed = new Set(["attemptId", "lessonId", "kind", "releaseId", "contentHash", "purpose", "runtimeId", "source", "files", "customInput", "caseIds", "limits", "sessionId"]);
  const extra = Object.keys(raw).filter((k) => !allowed.has(k));
  if (extra.length) throw new MalformedMessage(`unknown fields: ${extra.join(", ")}`);
  for (const key of ["attemptId", "lessonId", "releaseId", "contentHash", "runtimeId"] as const) {
    if (!nonEmpty(raw[key])) throw new MalformedMessage(`${key} is missing`);
  }
  if (raw.kind !== undefined && raw.kind !== "CODE" && raw.kind !== "PROJECT" && raw.kind !== "ENVIRONMENT") throw new MalformedMessage("kind is not CODE, PROJECT or ENVIRONMENT");
  const project = raw.kind === "PROJECT";
  const environment = raw.kind === "ENVIRONMENT";
  if (!PURPOSES.includes(raw.purpose as never)) throw new MalformedMessage("purpose is not one of the contract's");
  if (environment !== (raw.purpose === "VALIDATE_ENVIRONMENT") && !(environment && raw.purpose === "SUBMIT")) throw new MalformedMessage("purpose does not fit kind");
  if (environment && raw.purpose === "SUBMIT" && !nonEmpty(raw.sessionId)) throw new MalformedMessage("an ENVIRONMENT submit needs a sessionId");
  if (raw.sessionId !== undefined && raw.sessionId !== null && (!environment || raw.purpose !== "SUBMIT")) throw new MalformedMessage("sessionId belongs to an ENVIRONMENT submit");
  if (typeof raw.source !== "string" || Buffer.byteLength(raw.source) > 65536) throw new MalformedMessage("source is missing or over 64 KB");
  const custom = raw.customInput;
  if (custom !== undefined && custom !== null && (typeof custom !== "string" || Buffer.byteLength(custom) > 65536)) {
    throw new MalformedMessage("customInput is not a string of at most 64 KB");
  }
  const ids = raw.caseIds;
  if (!Array.isArray(ids) || ids.length > 50 || !ids.every(nonEmpty)) throw new MalformedMessage("caseIds is not a list of at most 50 ids");
  if (project) checkFiles(raw.files);
  else if (raw.files !== undefined) throw new MalformedMessage("files belong to a PROJECT job");
  const limits = raw.limits;
  if (!isObject(limits)) throw new MalformedMessage("limits is missing");
  // a PROJECT limit is the whole run, from install to report
  const ranges: [string, number, number][] = environment
    ? [["timeLimitMs", 100, 1800000], ["memoryLimitMb", 32, 2048], ["outputLimitBytes", 1024, 65536]]
    : project
    ? [["timeLimitMs", 100, 300000], ["memoryLimitMb", 32, 2048], ["outputLimitBytes", 1024, 65536]]
    : [["timeLimitMs", 100, 20000], ["memoryLimitMb", 32, 1024], ["outputLimitBytes", 1024, 65536]];
  for (const [key, min, max] of ranges) {
    const v = limits[key];
    if (!Number.isInteger(v) || (v as number) < min || (v as number) > max) throw new MalformedMessage(`limits.${key} is not an integer in ${min}..${max}`);
  }
  if (Object.keys(limits).some((k) => !ranges.some(([r]) => r === k))) throw new MalformedMessage("limits has unknown fields");
  return raw as unknown as LabRunRequested;
}

const MAX_FILES = 120;
const MAX_FILE_BYTES = 262144;
const MAX_FILES_BYTES = 3 * 1024 * 1024;

/** A PROJECT job's `files`: at most 120 files of 256 KB and 3 MB in all (the 2 MB project plus 1 MB of own files), as the contract says. Paths are judged when graded. */
function checkFiles(files: unknown) {
  if (!isObject(files)) throw new MalformedMessage("files is missing");
  const entries = Object.entries(files);
  if (entries.length > MAX_FILES) throw new MalformedMessage(`files has more than ${MAX_FILES} files`);
  let total = 0;
  for (const [, content] of entries) {
    if (typeof content !== "string") throw new MalformedMessage("a file's content is not a string");
    const bytes = Buffer.byteLength(content);
    if (bytes > MAX_FILE_BYTES) throw new MalformedMessage("a file is over 256 KB");
    total += bytes;
  }
  if (total > MAX_FILES_BYTES) throw new MalformedMessage("files are over 3 MB in all");
}

export interface JobDeps extends GradeDeps {
  /** The stack catalog; a PROJECT job without it is a runner failure. */
  stacks?: Map<string, Stack>;
  bundle?: (job: LabRunRequested) => Promise<Bundle>;
  log?: (message: string) => void;
}

/** Fetches the bundle and grades the job. A failure of the runner itself becomes an INTERNAL_ERROR result instead of an exception. */
export async function runJob(job: LabRunRequested, deps: JobDeps): Promise<LabRunCompleted> {
  const now = deps.now ?? (() => new Date());
  const startedAt = now().toISOString();
  try {
    if (job.kind === "ENVIRONMENT") throw new Error("an ENVIRONMENT job belongs to the session queue");
    const bundle = await (deps.bundle ?? ((j) => fetchBundle(j.releaseId, j.contentHash)))(job);
    if (bundle.kind === "ENVIRONMENT") throw new Error(`release ${job.releaseId} is an ENVIRONMENT release`);
    if (job.kind === "PROJECT") {
      if (bundle.kind !== "PROJECT") throw new Error(`release ${job.releaseId} is not a PROJECT release`);
      if (!deps.stacks) throw new Error("the runner has no stack catalog");
      return await gradeProject(job, bundle, { docker: deps.docker, stacks: deps.stacks, config: deps.config, now: deps.now });
    }
    if (bundle.kind === "PROJECT") throw new Error(`release ${job.releaseId} is a PROJECT release but the job is not`);
    return await gradeAttempt(job, bundle, deps);
  } catch (err) {
    deps.log?.(`attempt ${job.attemptId} failed inside the runner: ${(err as Error)?.message ?? err}`);
    return internalError(job.attemptId, startedAt, now().toISOString());
  }
}
