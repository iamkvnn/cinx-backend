import { createServer } from "node:http";
import { CODE_QUEUE, LabRunConsumer, processDelivery, PROJECT_QUEUE, SESSION_KEY, SESSION_QUEUE, SESSION_UPDATED_KEY } from "./amqp.js";
import { config } from "./config.js";
import { DockerodeClient } from "./docker.js";
import { runEnvironmentJob } from "./envcheck.js";
import { loadEnvironments } from "./envcatalog.js";
import { fetchBundle } from "./internal.js";
import { runJob } from "./job.js";
import { DockerodeLab } from "./labdocker.js";
import { RecipeImages } from "./recipe.js";
import { archiveHandler } from "./archive.js";
import { handlePreview } from "./preview.js";
import { log } from "./log.js";
import { checkSeconds, countSessionsWith, failures, registry, runSeconds, since } from "./metrics.js";
import { PROJECT_MAX_RUN_MS } from "./project.js";
import { loadCatalog } from "./runtimes.js";
import { processSessionDelivery, SessionService, type SessionUpdate } from "./session.js";
import { SocketHub } from "./socket.js";
import { loadStacks } from "./stacks.js";

/**
 * The lab runner: consumes `learning.lab.run.requested` (CODE) and `learning.lab.project-run.requested` (PROJECT), grades
 * each attempt in a sandbox container and publishes `runner.lab.run.completed`. The third queue carries ENVIRONMENT labs:
 * sessions (a learner's machine, its terminal, files and preview) and their checks. There is no database: sessions live in
 * the machines' labels. HTTP: `GET /health`, the session socket (`/lab-sessions/{id}/socket`) and the preview (`/preview/…`).
 */
const catalog = loadCatalog();
const stacks = loadStacks();
const docker = DockerodeClient.fromSocket(config.docker.socketPath);

await docker.ping().catch((err) => log(`docker is not reachable at ${config.docker.socketPath}: ${err.message}`));
for (const runtime of catalog.runtimes.values()) {
  if (!(await docker.hasImage(runtime.image).catch(() => false))) log(`image ${runtime.image} (${runtime.id}) is missing: run images/build.sh`);
}

for (const stack of stacks.values()) {
  if (!(await docker.hasImage(stack.image).catch(() => false))) log(`image ${stack.image} (stack ${stack.id}) is missing: run images/build.sh`);
}

// a project run may last up to PROJECT_MAX_RUN_MS, longer than a CODE attempt
const sweep = () =>
  docker
    .sweepStale(Math.max(config.attemptTimeoutMs, PROJECT_MAX_RUN_MS) * 2)
    .then((n) => n && log(`removed ${n} stale sandbox container(s)`))
    .catch((err) => log(`stale container sweep failed: ${err.message}`));
await sweep();
const sweepTimer = setInterval(() => void sweep(), 5 * 60_000);

const envCatalog = loadEnvironments();
for (const image of envCatalog.images.values()) {
  if (!(await docker.hasImage(image.image).catch(() => false))) log(`image ${image.image} (environment ${image.id}) is missing: run images/build.sh env`);
}
if (!config.lab.ticketSecret) log("LAB_SESSION_TICKET_SECRET is not set: every socket and preview ticket will be refused");

const lab = DockerodeLab.fromSocket(config, log);
const sessionConsumerRef: { current: LabRunConsumer | null } = { current: null };
// the broker may be away for a moment; a timer's ENDED waits for it
const publishUpdate = async (update: SessionUpdate) => {
  for (let attempt = 0; ; attempt++) {
    const publisher = sessionConsumerRef.current?.publisher;
    try {
      if (publisher) return await publisher.publishEvent(SESSION_UPDATED_KEY, "LabSessionUpdated", "LabSession", update.sessionId, update);
    } catch (err) {
      if (attempt >= 5) throw err;
    }
    if (attempt >= 60) throw new Error("the broker is not connected");
    await new Promise((r) => setTimeout(r, 1000));
  }
};
const sessions = new SessionService({ lab, catalog: envCatalog, config, bundle: fetchBundle, publish: publishUpdate, log });
const toPublish = await sessions.recover();
void sessions.ensureInfra().catch((err) => log(`lab proxy is not ready: ${err.message}`));
// a machine network whose machine is gone (a crash between the two removals) is removed by the next sweep
const netSweepTimer = setInterval(() => void lab.sweepNetworks().then((n) => n && log(`removed ${n} orphan machine network(s)`)).catch((err) => log(`machine network sweep failed: ${err.message}`)), 5 * 60_000);

// recipe images nobody used for RUNNER_RECIPE_IMAGE_GC_DAYS days are removed: at start-up, then every six hours
const recipeGc = () => void (sessions.recipes as RecipeImages).gc().then((n) => n && log(`removed ${n} unused recipe image(s)`)).catch((err) => log(`recipe image sweep failed: ${err.message}`));
recipeGc();
const recipeGcTimer = setInterval(recipeGc, 6 * 60 * 60_000);

const run = async (job: Parameters<typeof runJob>[0]) => {
  const mark = performance.now();
  const result = await runJob(job, { docker, runtimes: catalog.runtimes, stacks, config, log });
  runSeconds.observe({ kind: job.kind === "PROJECT" ? "PROJECT" : "CODE", outcome: result.outcome }, since(mark));
  if (result.outcome === "INTERNAL_ERROR") failures.inc({ reason: "run_internal" });
  return result;
};
const runEnvironment = async (job: Parameters<typeof runJob>[0]) => {
  const mark = performance.now();
  const result = await runEnvironmentJob(job, { sessions, catalog: envCatalog, bundle: (j) => fetchBundle(j.releaseId, j.contentHash), log });
  checkSeconds.observe({ purpose: job.purpose === "VALIDATE_ENVIRONMENT" ? "CHECK" : "SUBMIT", outcome: result.outcome }, since(mark));
  if (result.outcome === "INTERNAL_ERROR") failures.inc({ reason: "check_internal" });
  return result;
};
countSessionsWith(() => sessions.counts());
const consumer = new LabRunConsumer(config, CODE_QUEUE, config.maxParallel, run, log);
const projectConsumer = new LabRunConsumer(config, PROJECT_QUEUE, config.maxParallelProject, run, log);
const sessionConsumer = new LabRunConsumer(config, SESSION_QUEUE, config.lab.maxParallelSession, runEnvironment, log, {
  handler: (msg, io, publisher) =>
    msg.routingKey === SESSION_KEY
      ? processSessionDelivery(msg.content, io, { service: sessions, log })
      : processDelivery(msg.content, io, { run: runEnvironment, publish: (r) => publisher.publish(r), log }),
});
sessionConsumerRef.current = sessionConsumer;
consumer.start();
projectConsumer.start();
sessionConsumer.start();
for (const update of toPublish) void publishUpdate(update).catch((err) => log(`could not publish ENDED of session ${update.sessionId}: ${err.message}`));

const archive = archiveHandler({ sessions, secret: config.lab.ticketSecret, maxBytes: envCatalog.machine.archiveMaxMb * 1024 * 1024, log });
const server = createServer((req, res) => {
  if (archive(req, res)) return;
  if (req.method === "GET" && req.url === "/metrics") {
    void registry.metrics().then((body) => res.writeHead(200, { "content-type": registry.contentType }).end(body))
      .catch((err) => { log(`metrics failed: ${err.message}`); res.writeHead(500).end(); });
    return;
  }
  if (req.method === "GET" && req.url === "/health") {
    const up = consumer.connected && projectConsumer.connected && sessionConsumer.connected;
    res.writeHead(up ? 200 : 503, { "content-type": "application/json" });
    res.end(JSON.stringify({ status: up ? "UP" : "DOWN" }));
    return;
  }
  if (!handlePreview(req, res, { sessions, secret: config.lab.ticketSecret, via: "proxy", proxyHost: config.lab.previewProxyHost, proxyPort: config.lab.previewProxyPort, log })) res.writeHead(404).end();
});
const hub = new SocketHub({ sessions, catalog: envCatalog, secret: config.lab.ticketSecret, log });
hub.attach(server);
server.listen(config.port, () => log(`runner listening on :${config.port} (container runtime ${config.docker.containerRuntime}, ${config.maxParallel} code, ${config.maxParallelProject} project and ${config.lab.maxParallelSession} session jobs in parallel)`));

for (const signal of ["SIGTERM", "SIGINT"] as const) {
  process.once(signal, async () => {
    log(`${signal}: finishing the jobs in flight`);
    clearInterval(sweepTimer);
    clearInterval(netSweepTimer);
    clearInterval(recipeGcTimer);
    server.close();
    hub.close();
    sessions.shutdown();
    await Promise.all([consumer.stop(), projectConsumer.stop(), sessionConsumer.stop()]);
    process.exit(0);
  });
}
