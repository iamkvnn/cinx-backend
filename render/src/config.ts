import { fileURLToPath } from "node:url";

/** Settings from the environment; defaults match the host profile of the other services. */
const env = process.env;

function int(name: string, fallback: number) {
  const n = Number(env[name]);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : fallback;
}

const flag = (name: string, fallback: boolean) => {
  const v = (env[name] ?? "").trim().toLowerCase();
  return v === "" ? fallback : v === "true" || v === "1";
};

export const config = {
  port: int("RENDER_PORT", 8095),
  /** Builds at once; also the consumer's prefetch. A build owns a whole browser, so the default is one. */
  maxParallel: int("RENDER_MAX_PARALLEL", 1),
  rabbit: {
    /** A full URL wins over the host, port and credentials below. */
    url: (env.RENDER_AMQP_URL ?? "").trim(),
    host: env.RABBITMQ_HOST ?? "localhost",
    port: int("RABBITMQ_PORT", 5672),
    user: env.RABBITMQ_USERNAME ?? "cinx",
    password: env.RABBITMQ_PASSWORD ?? "",
  },
  /**
   * `contracts/lesson-style`: `layout-metrics.json` and `icons/*.json`, read at run time by the layout-set PPTX. The default is the
   * checkout's own folder (dev, tests); the image copies the files to /app/contracts/lesson-style and sets this variable.
   */
  lessonStyleDir: (env.RENDER_LESSON_STYLE_DIR ?? "").trim() || fileURLToPath(new URL("../../contracts/lesson-style", import.meta.url)),
  /** Where cinx-web's static scene bundle is served; the worker prints `<bundleUrl>/print.html` and draws nothing else. */
  bundleUrl: (env.RENDER_BUNDLE_URL ?? "http://localhost:4173").trim().replace(/\/+$/, ""),
  /** Page load, and then the wait for `document.body.dataset.ready === "true"`, each get this long. */
  readyTimeoutMs: int("RENDER_READY_TIMEOUT_MS", 60_000),
  pdfTimeoutMs: int("RENDER_PDF_TIMEOUT_MS", 120_000),
  browser: {
    /** Empty: Chrome Headless Shell from `ensureBrowser()` of @remotion/renderer, downloaded once. */
    executable: (env.RENDER_BROWSER_EXECUTABLE ?? "").trim(),
    /** Chrome's own sandbox needs privileges a container usually lacks; the image sets this to true. */
    noSandbox: flag("RENDER_CHROME_NO_SANDBOX", false),
    /** Origins besides the bundle's that the page may load from (fonts, say); everything else is blocked. */
    allowedOrigins: (env.RENDER_ALLOWED_ORIGINS ?? "").split(",").map((s) => s.trim()).filter(Boolean),
  },
  video: {
    /** How the Chrome that Remotion drives reaches this worker's own HTTP server, where a build's narration is served. */
    audioBaseUrl: (env.RENDER_AUDIO_BASE_URL ?? "").trim().replace(/\/+$/, "") || `http://127.0.0.1:${int("RENDER_PORT", 8095)}`,
    /** Remotion's frame workers; empty lets Remotion choose (half the cores). */
    concurrency: int("RENDER_VIDEO_CONCURRENCY", 0) || null,
    /** Scratch space for one build's narration and MP4; each build gets a directory that is removed afterwards. */
    tmpDir: (env.RENDER_TMP_DIR ?? "").trim(),
  },
  tts: {
    /** The `piper` executable (GPL-3.0, run as a separate process). */
    piperBinary: (env.PIPER_BINARY ?? "piper").trim(),
    /** Where the voice `.onnx` files and their `.onnx.json` sit. */
    piperVoicesDir: (env.PIPER_VOICES_DIR ?? "/opt/piper/voices").trim(),
    /** The voice used when a request names none. */
    defaultVoice: (env.RENDER_DEFAULT_VOICE ?? "vieneu-mai-anh").trim(),
    /** The VieNeu-TTS v3 Turbo server (apps/openai_speech.py): presets and the instructor's own cloned voice. */
    vieneuUrl: (env.VIENEU_URL ?? "http://localhost:8100").trim().replace(/\/+$/, ""),
    /** Sent as `Authorization: Bearer` when the server runs with VIENEU_API_KEY. */
    vieneuApiKey: env.VIENEU_API_KEY ?? "",
    /** One speech request (a sentence), and the reachability check at a build's start gets a tenth of it. */
    vieneuTimeoutMs: int("VIENEU_TIMEOUT_MS", 120_000),
    /** Google Cloud TTS is on only when one of these is set. */
    googleApiKey: env.GOOGLE_TTS_API_KEY ?? "",
    /** Path to a service-account JSON file. */
    googleCredentials: (env.GOOGLE_TTS_CREDENTIALS ?? "").trim(),
  },
  s3: {
    endpoint: (env.AWS_S3_ENDPOINT ?? "").trim(),
    bucket: (env.AWS_S3_BUCKET ?? "").trim(),
    region: (env.AWS_REGION ?? "us-east-1").trim(),
    /** True for a local S3-compatible store; Spaces in production uses virtual-hosted addressing. */
    pathStyle: (env.AWS_S3_PATH_STYLE ?? "").trim() === "true",
    accessKey: env.AWS_ACCESS_KEY ?? "",
    secretKey: env.AWS_SECRET_KEY ?? "",
    /** Empty keeps the object private: an unreviewed draft must not be readable by anyone with the URL. */
    // learning serves build files by their public CDN URL, as it does every course upload; keys carry the build UUID
    acl: (env.RENDER_S3_ACL ?? "public-read").trim(),
  },
};

export type Config = typeof config;
