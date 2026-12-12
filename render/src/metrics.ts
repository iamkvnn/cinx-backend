import { collectDefaultMetrics, Counter, Histogram, Registry } from "@prometheus-io/client";

/**
 * The worker's Prometheus series, served on `GET /metrics`. Labels come from fixed sets (kind, outcome, code), never from
 * ids or user text, so cardinality stays small.
 */
export const registry = new Registry();
collectDefaultMetrics({ register: registry, prefix: "cinx_render_" });

export const buildSeconds = new Histogram({
  name: "cinx_render_build_seconds",
  help: "A lesson build, from the request to the result being ready to publish",
  labelNames: ["kind", "outcome"] as const,
  buckets: [1, 2, 5, 10, 20, 30, 60, 120, 300],
  registers: [registry],
});

export const failures = new Counter({
  name: "cinx_render_failures_total",
  help: "Builds answered render.lesson.build.failed, by the contract's code",
  labelNames: ["code"] as const,
  registers: [registry],
});

export const templateImports = new Counter({
  name: "cinx_render_template_imports_total",
  help: "Template imports answered, by outcome (completed, or the contract's failure code)",
  labelNames: ["outcome"] as const,
  registers: [registry],
});

/** Seconds since a `performance.now()` mark */
export const since = (mark: number) => (performance.now() - mark) / 1000;
