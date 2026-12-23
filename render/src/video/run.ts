import { readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import type { BuildDeps } from "../build.js";
import { failed, invalidRequest, diagnostic, short } from "../outcome.js";
import { toWebVtt } from "../subtitles/vtt.js";
import { prepareStyleAssets } from "../style/assets.js";
import { VoiceError } from "../tts/index.js";
import { splitSentences } from "../tts/sentences.js";
import { concatWav, makeWav, parseWav, wavSeconds, type Wav } from "../tts/wav.js";
import type { BuildResult, LessonBuildProgress, LessonBuildRequested } from "../types.js";
import { buildTimeline, FPS, SENTENCE_GAP_SECONDS, type SceneSpeech, withLines } from "./timeline.js";

const MP4 = "video/mp4";
const VTT = "text/vtt";
/** Speech is the first tenth of a build's progress; the render is the rest. */
const SPEECH_SHARE = 10;

class Cancelled extends Error {}

/** Lets a progress report through at most once per interval; the first always passes. */
function throttled(send: (p: LessonBuildProgress) => void, intervalMs: number, now: () => number) {
  let last = -Infinity;
  return (p: LessonBuildProgress) => {
    if (now() - last < intervalMs) return;
    last = now();
    try {
      send(p);
    } catch {
      // progress is best effort
    }
  };
}

const cancelledResult = (buildId: string, renderedSeconds: number) => failed(buildId, "CANCELLED", "cancelled by the author", { renderedSeconds });

/**
 * A VIDEO build: the voice is checked against the list, each scene's narration is spoken sentence by sentence, the audio's
 * length sizes the scenes, Remotion renders the MP4 from the bundle, and the subtitles come from the same sentences.
 * Progress is sent at most every `progressIntervalMs`; a cancel stops the render and answers CANCELLED with the rendered seconds.
 */
export async function runVideoBuild(request: LessonBuildRequested, deps: BuildDeps): Promise<BuildResult> {
  const { buildId, scenes, language } = request;
  const { video, store } = deps;
  const voice = video.voices.resolve(request.voice);
  if (!voice) return invalidRequest(buildId, `voice ${request.voice} is not one of the available voices`);
  if (voice.own && !request.voiceSampleKey) return invalidRequest(buildId, "voice own needs a voiceSampleKey");
  // a voice speaks one language: an English lesson read by a Vietnamese voice is refused, not rendered
  if (voice.languageCode && !voice.languageCode.startsWith(`${request.language}-`)) {
    return invalidRequest(buildId, `voice ${voice.id} does not speak ${request.language}`);
  }

  const control = video.cancels.begin(buildId);
  const report = throttled((p) => video.progress(p), video.progressIntervalMs, video.now);
  const workDir = await video.makeWorkDir();
  let stopServing = () => {};
  try {
    let ownVoiceName: string | undefined;
    try {
      ({ ownVoiceName } = await video.prepareVoice(voice, { buildId, voiceSampleKey: request.voiceSampleKey }));
    } catch (err) {
      if (err instanceof VoiceError) return failed(buildId, err.code, err.message.slice(0, 500));
      deps.log(`build ${buildId} could not prepare its voice: ${diagnostic(err)}`);
      return failed(buildId, "RENDER_FAILED", short(err));
    }
    const synthesize = video.makeSynthesize(workDir, ownVoiceName);
    const speech: SceneSpeech[] = [];
    const files = new Map<string, string>();
    try {
      for (const [index, scene] of scenes.entries()) {
        const spoken: { text: string; seconds: number }[] = [];
        const wavs: Wav[] = [];
        for (const sentence of splitSentences(scene.narration, language)) {
          if (control.cancelled) throw new Cancelled();
          const { wavPath, seconds } = await synthesize(sentence, voice.id, language);
          wavs.push(parseWav(await readFile(wavPath)));
          spoken.push({ text: sentence, seconds });
        }
        if (wavs.length) {
          const joined = concatWav(wavs, SENTENCE_GAP_SECONDS);
          const path = join(workDir, `scene-${index}.wav`);
          await writeFile(path, makeWav(joined));
          files.set(scene.id, path);
          speech.push({ id: scene.id, sentences: spoken, audioSeconds: wavSeconds(joined), hintSeconds: scene.seconds });
        } else speech.push({ id: scene.id, sentences: [], audioSeconds: 0, hintSeconds: scene.seconds });
        report({ buildId, percent: Math.floor((SPEECH_SHARE * (index + 1)) / scenes.length), renderedSeconds: 0 });
      }
    } catch (err) {
      if (err instanceof Cancelled || control.cancelled) return cancelledResult(buildId, 0);
      deps.log(`build ${buildId} could not be narrated: ${diagnostic(err)}`);
      return failed(buildId, "RENDER_FAILED", short(err));
    }

    const timeline = buildTimeline(speech);
    const outputLocation = join(workDir, "lesson.mp4");
    const stopAudio = video.audioHost.register(buildId, files);
    let stopAssets = () => {};
    stopServing = () => {
      stopAudio();
      stopAssets();
    };
    try {
      const page = request.style ? await prepareStyleAssets(request.style, { store, host: video.audioHost, buildId, workDir, log: deps.log }) : null;
      stopAssets = page?.stop ?? stopAssets;
      await video.renderer.render({
        inputProps: {
          lessonTitle: request.lessonTitle,
          language,
          ...(page ? { style: page.style } : {}),
          scenes: scenes.map((s, i) => ({ ...withLines(s), durationInFrames: timeline.scenes[i].durationInFrames, sentenceFrames: timeline.scenes[i].sentenceFrames })),
          audio: scenes.filter((s) => files.has(s.id)).map((s) => ({ sceneId: s.id, src: video.audioHost.urlFor(buildId, s.id) })),
        },
        totalFrames: timeline.totalFrames,
        outputLocation,
        cancelSignal: control.cancelSignal,
        onProgress: ({ progress, renderedFrames }) => {
          control.setRenderedFrames(renderedFrames);
          const percent = Math.min(99, SPEECH_SHARE + Math.floor((100 - SPEECH_SHARE - 1) * progress));
          report({ buildId, percent, renderedSeconds: Math.floor(renderedFrames / FPS) });
        },
      });
    } catch (err) {
      if (control.cancelled) return cancelledResult(buildId, Math.floor(control.renderedFrames / FPS));
      deps.log(`build ${buildId} could not be rendered: ${diagnostic(err)}`);
      return failed(buildId, "RENDER_FAILED", short(err));
    } finally {
      stopServing();
    }

    const { video: videoKey, subtitles: subtitlesKey } = request.outputKeys as { video: string; subtitles: string };
    const vtt = Buffer.from(toWebVtt(timeline.cues), "utf8");
    let videoBytes: number;
    try {
      videoBytes = await store.putFile(videoKey, outputLocation, MP4);
      await store.put(subtitlesKey, vtt, VTT);
    } catch (err) {
      deps.log(`build ${buildId} could not be uploaded: ${diagnostic(err)}`);
      return failed(buildId, "UPLOAD_FAILED", short(err));
    }
    return {
      type: "completed",
      event: {
        buildId,
        files: [
          { role: "video", key: videoKey, contentType: MP4, bytes: videoBytes },
          { role: "subtitles", key: subtitlesKey, contentType: VTT, bytes: vtt.byteLength },
        ],
        durationSeconds: timeline.durationSeconds,
        rendererVersion: await deps.rendererVersion(),
      },
    };
  } finally {
    stopServing();
    control.end();
    await rm(workDir, { recursive: true, force: true }).catch(() => undefined);
  }
}
