import { collectDefaultMetrics, Counter, Gauge, Histogram, Registry } from "@prometheus-io/client";

/**
 * The runner's Prometheus series, served on `GET /metrics` and scraped by the stack's Prometheus (job `lab-runner`).
 * Labels come from fixed sets in code (kind, outcome, reason, purpose), never from ids or user text, so cardinality stays
 * small. Learning owns the queue, so "queued" sessions are learning's number, not the runner's.
 */
export const registry = new Registry();
collectDefaultMetrics({ register: registry, prefix: "cinx_runner_" });

type SessionRow = { state: string; purpose: string; n: number };
let sessionSource: () => SessionRow[] = () => [];

/** Where `cinx_lab_sessions` reads the machines held now; it is read at scrape time, so it is never stale. */
export function countSessionsWith(source: () => SessionRow[]) {
  sessionSource = source;
}

export const sessionsLive = new Gauge({
  name: "cinx_lab_sessions",
  help: "ENVIRONMENT machines the runner holds, by state and purpose",
  labelNames: ["state", "purpose"] as const,
  registers: [registry],
  collect() {
    this.reset();
    for (const row of sessionSource()) this.set({ state: row.state, purpose: row.purpose }, row.n);
  },
});

export const sessionStartSeconds = new Histogram({
  name: "cinx_lab_session_start_seconds",
  help: "From a START request to READY, or to FAILED",
  labelNames: ["result"] as const,
  buckets: [5, 10, 20, 30, 45, 60, 90, 120, 180, 300, 600],
  registers: [registry],
});

export const recipeBuildSeconds = new Histogram({
  name: "cinx_lab_recipe_build_seconds",
  help: "Building a STANDARD recipe image (a cache miss)",
  labelNames: ["result"] as const,
  buckets: [10, 30, 60, 120, 180, 300, 600, 900],
  registers: [registry],
});

export const recipeCache = new Counter({
  name: "cinx_lab_recipe_cache_total",
  help: "Recipe image lookups, hit or built",
  labelNames: ["result"] as const,
  registers: [registry],
});

export const checkSeconds = new Histogram({
  name: "cinx_lab_check_seconds",
  help: "An ENVIRONMENT submission or the instructor's check, from request to result",
  labelNames: ["purpose", "outcome"] as const,
  buckets: [1, 2, 5, 10, 20, 30, 60, 120, 300, 600],
  registers: [registry],
});

export const runSeconds = new Histogram({
  name: "cinx_lab_run_seconds",
  help: "A CODE or PROJECT attempt, from request to result",
  labelNames: ["kind", "outcome"] as const,
  buckets: [0.5, 1, 2, 5, 10, 20, 30, 60, 120, 180],
  registers: [registry],
});

export const failures = new Counter({
  name: "cinx_lab_failures_total",
  help: "Failures by reason: a machine that did not start, a refused session, an attempt the runner could not grade",
  labelNames: ["reason"] as const,
  registers: [registry],
});

export type FailureReason = "session_boot" | "session_limit" | "recipe_build" | "run_internal" | "check_internal";

/** Seconds since a `performance.now()` mark */
export const since = (mark: number) => (performance.now() - mark) / 1000;
