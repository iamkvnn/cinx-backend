import { failed, invalidRequest, diagnostic, short } from "./outcome.js";
import { fetchRendererVersion } from "./version.js";
import { rm } from "node:fs/promises";
import type { PdfRenderer } from "./pdf.js";
import { runSlidesBuild } from "./slides/run.js";
import type { ObjectStore } from "./store.js";
import { prepareStyleAssets } from "./style/assets.js";
import type { Synthesize } from "./tts/index.js";
import type { Voice, VoiceCatalog } from "./tts/voices.js";
import type { BuildResult, LessonBuildProgress, LessonBuildRequested, LessonStyle, PrintPayload } from "./types.js";
import type { AssetHost } from "./video/audio-host.js";
import type { CancelRegistry } from "./video/cancel.js";
import type { VideoRenderer } from "./video/remotion.js";
import { runVideoBuild } from "./video/run.js";
import { runVoiceSample } from "./voice-sample.js";

/** What a VIDEO build needs beyond the PDF printer and the bucket. Each is a seam a fake replaces in the tests. */
export interface VideoDeps {
  voices: VoiceCatalog;
  /** A speaker that writes its sentence WAVs into `workDir`; `ownVoiceName` is what `prepareVoice` enrolled the author's voice as. */
  makeSynthesize(workDir: string, ownVoiceName?: string): Synthesize;
  /** Makes the voice's engine ready before anything is spoken; throws a `VoiceError` (INVALID_REQUEST or RENDER_FAILED) when it cannot. */
  prepareVoice(voice: Voice, build: { buildId: string; voiceSampleKey?: string | null }): Promise<{ ownVoiceName?: string }>;
  renderer: VideoRenderer;
  audioHost: AssetHost;
  cancels: CancelRegistry;
  /** Sends `render.lesson.build.progress`; failures are the caller's to swallow. */
  progress(progress: LessonBuildProgress): void;
  progressIntervalMs: number;
  /** A fresh scratch directory; the build removes it. */
  makeWorkDir(): Promise<string>;
  now(): number;
}

export interface BuildDeps {
  renderer: PdfRenderer;
  store: ObjectStore;
  /** The bundle's version, read after the files are drawn; "unknown" when the bundle does not say. */
  rendererVersion(): Promise<string>;
  log(message: string): void;
  video: VideoDeps;
}

export { invalidRequest };

/** Reads the version of the bundle at `bundleUrl`. */
export const versionFrom = (bundleUrl: string) => () => fetchRendererVersion(bundleUrl);

/**
 * Runs `draw` with the page's copy of the request's style: its images downloaded and served by this worker (BR-AIS-06, the print
 * page may load only the bundle's origin and the worker's). No style, or the Cinx default, draws with none.
 */
export async function withPageStyle<T>(request: LessonBuildRequested, deps: BuildDeps, draw: (style: LessonStyle | undefined) => Promise<T>): Promise<T> {
  if (!request.style) return draw(undefined);
  const workDir = await deps.video.makeWorkDir();
  let stop = () => {};
  try {
    const page = await prepareStyleAssets(request.style, { store: deps.store, host: deps.video.audioHost, buildId: request.buildId, workDir, log: deps.log });
    stop = page.stop;
    return await draw(page.style);
  } finally {
    stop();
    await rm(workDir, { recursive: true, force: true }).catch(() => undefined);
  }
}

/** What the print page reads: the lesson, its scenes with their layout, cues and steps, and the style when the course has one. */
export const printPayload = (request: LessonBuildRequested, style: LessonStyle | undefined, mode?: "slides"): PrintPayload => ({
  lessonTitle: request.lessonTitle,
  language: request.language,
  scenes: request.scenes,
  ...(style ? { style } : {}),
  ...(mode ? { mode } : {}),
});

/** One build, by kind. Never throws: every outcome is an event learning can settle on. */
export async function runBuild(request: LessonBuildRequested, deps: BuildDeps): Promise<BuildResult> {
  if (request.kind === "VIDEO") return runVideoBuild(request, deps);
  if (request.kind === "VOICE_SAMPLE") return runVoiceSample(request, deps);
  if (request.kind === "SLIDES") return runSlidesBuild(request, deps);
  return runReadingPdf(request, deps);
}

async function runReadingPdf(request: LessonBuildRequested, deps: BuildDeps): Promise<BuildResult> {
  const { buildId } = request;
  const key = request.outputKeys.pdf as string;

  let rendered: Awaited<ReturnType<PdfRenderer["render"]>>;
  try {
    rendered = await withPageStyle(request, deps, (style) => deps.renderer.render(printPayload(request, style)));
  } catch (err) {
    deps.log(`build ${buildId} could not be rendered: ${diagnostic(err)}`);
    return failed(buildId, "RENDER_FAILED", short(err));
  }
  try {
    await deps.store.put(key, rendered.pdf, "application/pdf");
  } catch (err) {
    deps.log(`build ${buildId} could not be uploaded: ${diagnostic(err)}`);
    return failed(buildId, "UPLOAD_FAILED", short(err));
  }
  const rendererVersion = await deps.rendererVersion();
  return {
    type: "completed",
    event: {
      buildId,
      files: [{ role: "pdf", key, contentType: "application/pdf", bytes: rendered.pdf.byteLength }],
      ...(rendered.pages > 0 ? { pages: rendered.pages } : {}),
      rendererVersion,
    },
  };
}
