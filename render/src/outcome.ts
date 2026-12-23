import type { BuildResult, FailureCode, LessonBuildFailed } from "./types.js";

/** Worker diagnostics retain stack and nested causes. Keep signed query strings and credentials out of logs. */
export function diagnostic(err: unknown): string {
  const seen = new Set<unknown>();
  const details: string[] = [];
  while (err != null && !seen.has(err)) {
    seen.add(err);
    details.push(err instanceof Error ? err.stack || err.message : String(err));
    err = err instanceof Error ? err.cause : undefined;
  }
  return details.join("\nCaused by: ")
    .replace(/(https?:\/\/[^\s?#"']+)\?[^\s"']+/gi, "$1?[redacted]")
    .replace(/(https?:\/\/)[^/\s@]+@/gi, "$1[redacted]@")
    .replace(/\b(Bearer|Basic)\s+[\w.+/=-]+/gi, "$1 [redacted]");
}

/** Never forward navigation errors containing the page body or signed URLs. */
export const short = (err: unknown) => {
  const text = String((err as Error)?.message ?? err);
  if (/getStaticCompositions|getting compositions|\/remotion\/index\.html/i.test(text)) {
    return "The Remotion video bundle could not be loaded.";
  }
  if (/<[!/?a-z]|https?:\/\//i.test(text)) return "The render worker could not load a required resource.";
  return text.split(/[\r\n]/, 1)[0].slice(0, 180);
};

export const failed = (buildId: string, code: FailureCode, message: string, extra: Partial<LessonBuildFailed> = {}): BuildResult => ({
  type: "failed",
  event: { ...extra, buildId, code, message: short(message) },
});

export const invalidRequest = (buildId: string, message: string) => failed(buildId, "INVALID_REQUEST", message.slice(0, 500));
