import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import Ajv2020Module from "ajv/dist/2020.js";
import { default as addFormats } from "ajv-formats";
import { parse } from "yaml";
import { mkdtemp, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { BuildDeps, VideoDeps } from "../src/build.ts";
import { buildVoiceCatalog } from "../src/tts/index.ts";
import { makeWav, silentWav } from "../src/tts/wav.ts";
import { CancelRegistry } from "../src/video/cancel.ts";
import type { VideoJob } from "../src/video/remotion.ts";
import type { PdfRenderer } from "../src/pdf.ts";
import type { ObjectStore } from "../src/store.ts";
import type { LessonBuildProgress, LessonBuildRequested, LessonScene } from "../src/types.ts";

const here = dirname(fileURLToPath(import.meta.url));
export const repoRoot = resolve(here, "../..");

/** Validators for the contract's schemas, taken from the AsyncAPI file itself. */
const Ajv2020 = ((Ajv2020Module as unknown as { default?: unknown }).default ?? Ajv2020Module) as typeof Ajv2020Module.default;
const STYLE_ID = "https://cinx.dev/contracts/lesson-style/style-spec.schema.json";
const ILLUSTRATION_ID = "https://cinx.dev/contracts/lesson-style/illustration.schema.json";

export function contractValidators() {
  // the events file points at the style schema by a relative path; here it is the schema's own $id
  const source = readFileSync(resolve(repoRoot, "contracts/asyncapi/cinx-events.yaml"), "utf8").replaceAll("../lesson-style/style-spec.schema.json", STYLE_ID).replaceAll("../lesson-style/illustration.schema.json", ILLUSTRATION_ID);
  const doc = parse(source) as { components: { schemas: Record<string, unknown> } };
  const ajv = new Ajv2020({ strict: false, allErrors: true });
  addFormats.default ? addFormats.default(ajv as never) : (addFormats as unknown as (a: unknown) => void)(ajv);
  ajv.addSchema(JSON.parse(readFileSync(resolve(repoRoot, "contracts/lesson-style/style-spec.schema.json"), "utf8")));
  ajv.addSchema(JSON.parse(readFileSync(resolve(repoRoot, "contracts/lesson-style/illustration.schema.json"), "utf8")));
  ajv.addSchema({ components: doc.components }, "events");
  const get = (name: string) => ajv.getSchema(`events#/components/schemas/${name}`)!;
  return {
    requested: get("LessonBuildRequestedPayload"),
    completed: get("LessonBuildCompletedPayload"),
    failed: get("LessonBuildFailedPayload"),
    progress: get("LessonBuildProgressPayload"),
    headers: get("EventHeaders"),
    style: ajv.getSchema(STYLE_ID)!,
    templateRequested: get("BrandTemplateImportRequestedPayload"),
    templateCompleted: get("BrandTemplateImportCompletedPayload"),
    templateFailed: get("BrandTemplateImportFailedPayload"),
  };
}

export const scene = (over: Partial<LessonScene> = {}): LessonScene => ({
  id: "s1", kind: "bullets", heading: "Why indexes help", lines: ["a B-tree keeps keys sorted", "a lookup is O(log n)"], narration: "Indexes keep keys sorted.", seconds: 20, ...over,
});

export const baseRequest: LessonBuildRequested = {
  buildId: "b-1",
  courseId: "c-1",
  lessonId: "l-1",
  kind: "READING_PDF",
  language: "en",
  voice: null,
  lessonTitle: "Indexes in MySQL",
  draftVersion: 3,
  scenes: [scene(), scene({ id: "s2", kind: "code", heading: "Create one", lines: [], code: "CREATE INDEX i ON t (c);" })],
  outputKeys: { pdf: "ai-builds/b-1/lesson.pdf" },
};

export const requestBody = (over: Record<string, unknown> = {}) => Buffer.from(JSON.stringify({ ...baseRequest, ...over }));

export const videoRequest = (over: Partial<LessonBuildRequested> = {}): LessonBuildRequested => ({
  ...baseRequest,
  kind: "VIDEO",
  // the one licensed voice speaks Vietnamese, so a video lesson in the fixtures is Vietnamese
  language: "vi",
  voice: "vi-vais1000",
  scenes: [
    scene({ id: "s1", narration: "Indexes keep keys sorted. A lookup is fast." }),
    scene({ id: "s2", kind: "code", heading: "Create one", lines: [], code: "CREATE INDEX i ON t (c);", narration: "Create one with a single statement." }),
  ],
  outputKeys: { video: "ai-builds/b-1/lesson.mp4", subtitles: "ai-builds/b-1/lesson.vtt" },
  ...over,
});

export const slidesRequest = (over: Partial<LessonBuildRequested> = {}): LessonBuildRequested => ({
  ...baseRequest,
  kind: "SLIDES",
  outputKeys: { pdf: "ai-builds/b-1/slides.pdf", pptx: "ai-builds/b-1/slides.pptx" },
  ...over,
});

/** Narration speaks at ten characters a second, as a WAV of silence at 8 kHz. */
export const SPEECH_RATE = 10;

/** Fakes for the handler: a renderer that records what it was given and a store that records the upload. */
export function fakeDeps(over: Partial<BuildDeps> = {}, videoOver: Partial<VideoDeps> = {}) {
  const uploads: { key: string; bytes: number; contentType: string }[] = [];
  const rendered: unknown[] = [];
  const renderer: PdfRenderer = {
    render: async (payload) => {
      rendered.push(payload);
      return { pdf: new Uint8Array(1234), pages: 3 };
    },
  };
  const store: ObjectStore = {
    put: async (key, body, contentType) => {
      uploads.push({ key, bytes: body.byteLength, contentType });
    },
    putFile: async (key, path, contentType) => {
      const { size } = await stat(path);
      uploads.push({ key, bytes: size, contentType });
      return size;
    },
    get: async (key) => {
      throw new Error(`no object ${key}`);
    },
  };

  const spoken: string[] = [];
  const progress: LessonBuildProgress[] = [];
  const jobs: VideoJob[] = [];
  const hosted: { buildId: string; sceneIds: string[]; stopped: boolean }[] = [];
  const assetsHosted: { buildId: string; names: string[]; stopped: boolean }[] = [];
  const clock = { ms: 0 };
  const video: VideoDeps = {
    voices: buildVoiceCatalog({ defaultVoice: "vi-vais1000", googleApiKey: "", googleCredentials: "" }),
    prepareVoice: async () => ({}),
    makeSynthesize: (workDir) => {
      let n = 0;
      return async (sentence) => {
        spoken.push(sentence);
        const wavPath = join(workDir, `fake-${++n}.wav`);
        await writeFile(wavPath, makeWav(silentWav({ sampleRate: 8000, channels: 1, bitsPerSample: 16 }, sentence.length / SPEECH_RATE)));
        return { wavPath, seconds: sentence.length / SPEECH_RATE };
      };
    },
    renderer: {
      render: async (job) => {
        jobs.push(job);
        job.onProgress({ progress: 1, renderedFrames: job.totalFrames });
        await writeFile(job.outputLocation, Buffer.alloc(4096));
      },
    },
    audioHost: {
      register: (buildId, files) => {
        const entry = { buildId, sceneIds: [...files.keys()], stopped: false };
        hosted.push(entry);
        return () => { entry.stopped = true; };
      },
      urlFor: (buildId, sceneId) => `http://worker/audio/${buildId}/${sceneId}.wav`,
      registerAssets: (buildId, assets) => {
        const entry = { buildId, names: [...assets.keys()], stopped: false };
        assetsHosted.push(entry);
        return () => { entry.stopped = true; };
      },
      assetUrl: (buildId, name) => `http://worker/asset/${buildId}/${name}`,
    },
    cancels: new CancelRegistry(),
    progress: (p) => progress.push(p),
    progressIntervalMs: 5000,
    makeWorkDir: () => mkdtemp(join(tmpdir(), "cinx-render-test-")),
    now: () => clock.ms,
    ...videoOver,
  };
  const deps: BuildDeps = { renderer, store, rendererVersion: async () => "web-1.4.0", log: () => {}, video, ...over };
  return { deps, uploads, rendered, video, spoken, progress, jobs, hosted, assetsHosted, clock };
}
