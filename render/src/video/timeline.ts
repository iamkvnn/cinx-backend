import type { Cue } from "../subtitles/vtt.js";
import type { LessonScene } from "../types.js";

export const FPS = 30;
/** Silence after a scene's last word, so the next scene does not start on top of it. */
export const SCENE_PAD_SECONDS = 0.6;
/** Silence between two sentences of one scene. */
export const SENTENCE_GAP_SECONDS = 0.2;
/** A scene with no narration is shown this long unless its `seconds` says otherwise. */
export const SILENT_SCENE_SECONDS = 3;

/** `ceil(seconds * 30)`, without a float error such as 2.1 * 30 = 63.00000000000001 costing a frame. */
export const framesFor = (seconds: number) => Math.max(1, Math.ceil(seconds * FPS - 1e-6));

export interface SceneSpeech {
  id: string;
  sentences: { text: string; seconds: number }[];
  /** Length of the scene's concatenated audio; 0 when there is no narration. */
  audioSeconds: number;
  /** The scene's own `seconds` hint, used only when it has no narration. */
  hintSeconds?: number;
}

export interface SceneTiming {
  id: string;
  audioSeconds: number;
  durationInFrames: number;
  startSeconds: number;
  /** The frame, counted from the scene's own start, where each sentence begins; what a cue (a sentence index) turns into. */
  sentenceFrames: number[];
}

export interface Timeline {
  scenes: SceneTiming[];
  cues: Cue[];
  totalFrames: number;
  /** The video's length: every scene's frames at 30 fps. */
  durationSeconds: number;
}

/**
 * Lays the scenes end to end. A scene lasts its audio plus a pad, rounded up to whole frames, and its sentences' cues start
 * where the scene starts, so the subtitles stay on the speech however the frames round.
 */
export function buildTimeline(scenes: SceneSpeech[]): Timeline {
  const timings: SceneTiming[] = [];
  const cues: Cue[] = [];
  let frames = 0;
  for (const scene of scenes) {
    const hasAudio = scene.sentences.length > 0 && scene.audioSeconds > 0;
    const seconds = hasAudio ? scene.audioSeconds + SCENE_PAD_SECONDS : scene.hintSeconds && scene.hintSeconds > 0 ? scene.hintSeconds : SILENT_SCENE_SECONDS;
    const startSeconds = frames / FPS;
    const durationInFrames = framesFor(seconds);
    let at = startSeconds;
    const sentenceFrames: number[] = [];
    for (const sentence of scene.sentences) {
      cues.push({ start: at, end: at + sentence.seconds, text: sentence.text });
      sentenceFrames.push(Math.min(durationInFrames - 1, Math.round((at - startSeconds) * FPS)));
      at += sentence.seconds + SENTENCE_GAP_SECONDS;
    }
    timings.push({ id: scene.id, audioSeconds: hasAudio ? scene.audioSeconds : 0, durationInFrames, startSeconds, sentenceFrames: hasAudio ? sentenceFrames : [] });
    frames += durationInFrames;
  }
  return { scenes: timings, cues, totalFrames: frames, durationSeconds: Math.round((frames / FPS) * 1000) / 1000 };
}

/** The video composition joins `lines`, which the contract allows to be absent. */
export const withLines = (scene: LessonScene): LessonScene => ({ ...scene, lines: scene.lines ?? [] });
