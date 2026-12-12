import type { CancelSignal } from "@remotion/renderer";
import type { LessonScene, LessonStyle } from "../types.js";
import { FPS } from "./timeline.js";

/** What a render gets: the composition's props (data only), where to write, and how to report and stop. */
export interface VideoJob {
  inputProps: {
    lessonTitle: string;
    language: "vi" | "en";
    /** Image keys are worker URLs; absent draws the Cinx default. */
    style?: LessonStyle;
    /** `sentenceFrames[i]` is the frame, from the scene's start, where narration sentence i begins; empty without narration. */
    scenes: (LessonScene & { durationInFrames: number; sentenceFrames: number[] })[];
    audio: { sceneId: string; src: string }[];
  };
  totalFrames: number;
  outputLocation: string;
  cancelSignal: CancelSignal;
  /** `progress` is 0 to 1. */
  onProgress(progress: { progress: number; renderedFrames: number }): void;
}

/** Renders the lesson's MP4; a fake stands in for it in the handler's tests. */
export interface VideoRenderer {
  render(job: VideoJob): Promise<void>;
}

export interface RemotionOptions {
  bundleUrl: string;
  /** Chrome Headless Shell, the same binary the PDF renderer drives. */
  executable: () => Promise<string>;
  timeoutMs: number;
  concurrency: number | null;
  log?: (message: string) => void;
}

export const COMPOSITION_ID = "LessonVideo";

/**
 * Remotion over cinx-web's static bundle at `<bundleUrl>/remotion/`: composition `LessonVideo`, h264, 30 fps. The worker only
 * hands the composition data (BR-AIC-12); the scene components are the bundle's.
 */
export class RemotionVideoRenderer implements VideoRenderer {
  private executable: Promise<string> | null = null;

  constructor(private readonly opts: RemotionOptions) {}

  async render(job: VideoJob): Promise<void> {
    // loaded on the first video: the PDF-only paths never pay for it
    const { selectComposition, renderMedia } = await import("@remotion/renderer");
    this.executable ??= this.opts.executable();
    const browserExecutable = await this.executable;
    const serveUrl = `${this.opts.bundleUrl}/remotion/`;
    const common = { serveUrl, browserExecutable, timeoutInMilliseconds: this.opts.timeoutMs, logLevel: "warn" as const };

    const composition = await selectComposition({ ...common, id: COMPOSITION_ID, inputProps: job.inputProps });
    await renderMedia({
      ...common,
      // the audio sized the scenes, so its total is the video's length whatever the bundle's own default says
      composition: { ...composition, fps: FPS, durationInFrames: job.totalFrames },
      codec: "h264",
      inputProps: job.inputProps,
      outputLocation: job.outputLocation,
      cancelSignal: job.cancelSignal,
      concurrency: this.opts.concurrency,
      onProgress: (p) => job.onProgress({ progress: p.progress, renderedFrames: p.renderedFrames }),
    });
  }
}
