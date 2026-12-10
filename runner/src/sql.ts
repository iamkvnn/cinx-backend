import type { Config } from "./config.js";
import type { GradeBody } from "./grade.js";
import { caseResult, cut, limitStatus, MAX_COMPILE_BYTES, MAX_STDOUT_BYTES } from "./results.js";
import type { Sandbox } from "./sandbox.js";
import type { Comparator, LabBundle, LabRunRequested } from "./types.js";

/** The server lives and dies with the container: its data directory is on the tmpfs, reached over a unix socket only. */
const START_SCRIPT = `set -e
mkdir -p /work/sock
initdb -D /work/pgdata -U postgres -A trust --no-sync -E UTF8 --locale=C.UTF-8 >/dev/null
pg_ctl -D /work/pgdata -w -t 30 -l /work/pg.log -o "-c listen_addresses='' -c unix_socket_directories=/work/sock -c fsync=off -c synchronous_commit=off -c full_page_writes=off -c max_connections=8 -c shared_buffers=16MB -c wal_level=minimal -c max_wal_senders=0" start >/dev/null`;

const PSQL = ["psql", "-X", "-q", "-h", "/work/sock", "-v", "ON_ERROR_STOP=1"];

/** After the setup script, the learner's role may only read: SELECT on every schema, no temp tables, read-only transactions. */
function lockdown(statementTimeoutMs: number) {
  return `REVOKE TEMP ON DATABASE lab FROM PUBLIC;
DO $$ DECLARE s text; BEGIN
  FOR s IN SELECT nspname FROM pg_namespace WHERE nspname NOT LIKE 'pg\\_%' AND nspname <> 'information_schema' LOOP
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO learner', s);
    EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA %I TO learner', s);
  END LOOP;
END $$;
ALTER ROLE learner SET default_transaction_read_only = on;
ALTER ROLE learner SET statement_timeout = ${Math.max(100, Math.floor(statementTimeoutMs))};`;
}

/**
 * PostgreSQL attempt: a fresh database in the attempt's container, the lab's setup script, then the learner's query as a
 * SELECT-only role in read-only transactions. The output is psql's unaligned table: a header row, one row per line,
 * fields separated by a tab, NULL written as NULL, no footer. Cases only differ by their expected output; the query runs once.
 */
export async function gradeSql(sandbox: Sandbox, job: LabRunRequested, bundle: LabBundle, comparator: Comparator, config: Config): Promise<GradeBody> {
  const step = { timeoutMs: 60_000, stdoutLimit: MAX_COMPILE_BYTES, stderrLimit: MAX_COMPILE_BYTES };
  const started = await sandbox.run(["sh", "-c", START_SCRIPT], step);
  if (started.exitCode !== 0) throw new Error(`postgres did not start: ${started.stderr.trim() || started.stdout.trim()}`);

  const admin = [...PSQL, "-U", "postgres"];
  const created = await sandbox.run([...admin, "-d", "postgres", "-c", "CREATE DATABASE lab", "-c", "CREATE ROLE learner LOGIN"], step);
  if (created.exitCode !== 0) throw new Error(`postgres setup failed: ${created.stderr.trim()}`);

  const setup = await sandbox.run([...admin, "-d", "lab", "-f", "-"], { ...step, stdin: bundle.sqlSetup ?? "", timeoutMs: Math.min(config.compileTimeoutMs, 60_000) });
  if (setup.exitCode !== 0) {
    return { outcome: "COMPILE_ERROR", compileOutput: cut(`SQL setup failed: ${setup.stderr.trim()}`, MAX_COMPILE_BYTES), cases: [] };
  }
  const locked = await sandbox.run([...admin, "-d", "lab", "-c", lockdown(job.limits.timeLimitMs)], step);
  if (locked.exitCode !== 0) throw new Error(`postgres lockdown failed: ${locked.stderr.trim()}`);

  const query = job.source.trim();
  const refuse = query.startsWith("\\") || query.includes("\0");
  const res = refuse
    ? { exitCode: 1, stdout: "", stderr: "psql meta-commands are not allowed.", timedOut: false, stdoutExceeded: false, stderrExceeded: false, elapsedMs: 0, attemptExpired: false }
    : await sandbox.run(
        [...PSQL, "-U", "learner", "-d", "lab", "-A", "-F", "\t", "-P", "footer=off", "-P", "null=NULL", "-c", query],
        { timeoutMs: job.limits.timeLimitMs, stdoutLimit: job.limits.outputLimitBytes },
      );
  const memoryKb = await sandbox.peakMemoryKb();

  if (job.purpose === "RUN" && job.customInput != null) {
    const failure = limitStatus(res);
    const text = failure ? [res.stdout, res.stderr.trim() || failure].filter((p) => p.trim()).join("\n") : res.stdout;
    return { outcome: "OK", compileOutput: null, customOutput: cut(text, MAX_STDOUT_BYTES), cases: [] };
  }

  const byId = new Map(bundle.cases.map((c) => [c.id, c]));
  const cases = job.caseIds.map((id) => {
    const c = byId.get(id);
    if (!c) throw new Error(`the bundle has no case ${id}`);
    return caseResult(id, res, memoryKb, {
      outputLimit: job.limits.outputLimitBytes,
      expected: c.expected,
      collectOnly: job.purpose === "EXPECTED",
      comparator,
      tolerance: bundle.floatTolerance,
      fileName: "query.sql",
      lineOffset: 0,
    });
  });
  return { outcome: "OK", compileOutput: null, cases };
}
