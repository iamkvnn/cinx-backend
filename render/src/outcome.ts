import type { BuildResult, FailureCode, LessonBuildFailed } from "./types.js";

/** The contract caps `message` at 500 characters. */
export const short = (err: unknown) => String((err as Error)?.message ?? err).slice(0, 500);

export const failed = (buildId: string, code: FailureCode, message: string, extra: Partial<LessonBuildFailed> = {}): BuildResult => ({
  type: "failed",
  event: { buildId, code, message, ...extra },
});

export const invalidRequest = (buildId: string, message: string) => failed(buildId, "INVALID_REQUEST", message.slice(0, 500));
