import { mkdtemp } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { BuildConsumer } from "./amqp.js";
import { resolveBrowserExecutable } from "./browser.js";
import { runBuild, versionFrom } from "./build.js";
import { config } from "./config.js";
import { log } from "./log.js";
import { buildSeconds, failures, registry, since, templateImports } from "./metrics.js";
import { ChromePdfRenderer } from "./pdf.js";
import { S3Store } from "./store.js";
import { TemplateImportConsumer } from "./template/consumer.js";
import { buildVoiceCatalog, createSynthesize, prepareVoice, VieneuClient } from "./tts/index.js";
import { HttpAssetHost } from "./video/audio-host.js";
import { CancelRegistry } from "./video/cancel.js";
import { RemotionVideoRenderer } from "./video/remotion.js";

/**
 * The lesson render worker: consumes `learning.lesson.build.requested`, prints a READING_PDF build's scenes with headless
 * Chromium from cinx-web's bundle, uploads the PDF to the key the request names and publishes `render.lesson.build.completed`
 * (or `.failed`). VIDEO builds speak the narration (VieNeu by default, or Piper, or Google TTS when configured), render it with Remotion from the same
 * bundle and upload the MP4 and WebVTT; SLIDES builds upload a slides PDF and a PPTX; VOICE_SAMPLE builds speak one sentence in
 * an instructor's own cloned voice. No database and no endpoint of learning's: it reports by events only. HTTP: `GET /health`, `GET /metrics`.
 */
// the print page draws a style's images from this worker (`/asset/...`), so its origin is one the page may load
const assetOrigin = new URL(config.video.audioBaseUrl).origin;
const renderer = new ChromePdfRenderer({
  bundleUrl: config.bundleUrl,
  readyTimeoutMs: config.readyTimeoutMs,
  pdfTimeoutMs: config.pdfTimeoutMs,
  browser: { ...config.browser, allowedOrigins: [...config.browser.allowedOrigins, assetOrigin] },
  executable: () => resolveBrowserExecutable(config.browser),
  log,
});
const executable = () => resolveBrowserExecutable(config.browser);
const store = new S3Store(config.s3);
const voices = buildVoiceCatalog(config.tts);
const vieneu = new VieneuClient({ url: config.tts.vieneuUrl, apiKey: config.tts.vieneuApiKey, timeoutMs: config.tts.vieneuTimeoutMs });
const audioHost = new HttpAssetHost(config.video.audioBaseUrl);
const cancels = new CancelRegistry();
const videoRenderer = new RemotionVideoRenderer({ bundleUrl: config.bundleUrl, executable, timeoutMs: config.readyTimeoutMs, concurrency: config.video.concurrency, log });
if (!config.s3.bucket) log("AWS_S3_BUCKET is not set: every upload will fail");

const run = async (request: Parameters<typeof runBuild>[0]) => {
  const mark = performance.now();
  const result = await runBuild(request, {
    renderer,
    store,
    rendererVersion: versionFrom(config.bundleUrl),
    log,
    video: {
      voices,
      makeSynthesize: (workDir, ownVoiceName) => createSynthesize({ catalog: voices, tts: config.tts, workDir, vieneu, ownVoiceName }),
      prepareVoice: (voice, build) => prepareVoice({ vieneu, store, log }, voice, build),
      renderer: videoRenderer,
      audioHost,
      cancels,
      progress: (p) => consumer.publishProgress(p),
      progressIntervalMs: 5_000,
      makeWorkDir: () => mkdtemp(join(config.video.tmpDir || tmpdir(), "cinx-render-")),
      now: Date.now,
    },
  });
  buildSeconds.observe({ kind: request.kind, outcome: result.type }, since(mark));
  return result;
};
const consumer = new BuildConsumer(config, run, log, (result) => {
  if (result.type === "failed") failures.inc({ code: result.event.code });
}, (buildId) => {
  if (cancels.cancel(buildId)) log(`build ${buildId}: cancel requested`);
}, [new TemplateImportConsumer({ store, log, onResult: (r) => templateImports.inc({ outcome: r.type === "completed" ? "completed" : r.event.code }) })]);
consumer.start();

const server = createServer((req, res) => {
  if (audioHost.handle(req, res)) return;
  if (req.method === "GET" && req.url === "/metrics") {
    void registry.metrics().then((body) => res.writeHead(200, { "content-type": registry.contentType }).end(body))
      .catch((err) => { log(`metrics failed: ${err.message}`); res.writeHead(500).end(); });
    return;
  }
  if (req.method === "GET" && req.url === "/health") {
    res.writeHead(consumer.connected ? 200 : 503, { "content-type": "application/json" });
    res.end(JSON.stringify({ status: consumer.connected ? "UP" : "DOWN" }));
    return;
  }
  res.writeHead(404).end();
});
server.listen(config.port, () => log(`render listening on :${config.port} (bundle ${config.bundleUrl}, ${config.maxParallel} build(s) in parallel)`));

for (const signal of ["SIGTERM", "SIGINT"] as const) {
  process.once(signal, async () => {
    log(`${signal}: finishing the builds in flight`);
    server.close();
    await consumer.stop();
    process.exit(0);
  });
}
