import { readFile, rm } from "node:fs/promises";
import type { BuildDeps } from "./build.js";
import { failed, invalidRequest, diagnostic, short } from "./outcome.js";
import { VoiceError } from "./tts/index.js";
import { OWN_VOICE_ID } from "./tts/voices.js";
import { parseWav } from "./tts/wav.js";
import type { BuildResult, LessonBuildRequested } from "./types.js";

const WAV = "audio/wav";

/**
 * A VOICE_SAMPLE build (UC-AIC-07 step 3): the author's recording is enrolled as their own voice, `scenes[0].narration` is
 * spoken once with it, and the WAV goes to `outputKeys.audio` so they can hear the clone. No video, no PDF, no minutes.
 */
export async function runVoiceSample(request: LessonBuildRequested, deps: BuildDeps): Promise<BuildResult> {
  const { buildId } = request;
  const { video, store } = deps;
  if (request.voice !== OWN_VOICE_ID) return invalidRequest(buildId, "a VOICE_SAMPLE build needs voice own");
  if (!request.voiceSampleKey) return invalidRequest(buildId, "voice own needs a voiceSampleKey");
  const narration = request.scenes[0]?.narration.replace(/\s+/g, " ").trim() ?? "";
  if (!narration) return invalidRequest(buildId, "scenes[0].narration is empty");
  const voice = video.voices.resolve(OWN_VOICE_ID);
  if (!voice) return invalidRequest(buildId, "voice own is not available");
  const key = request.outputKeys.audio as string;

  const workDir = await video.makeWorkDir();
  try {
    let wav: Buffer;
    let seconds: number;
    try {
      const { ownVoiceName } = await video.prepareVoice(voice, { buildId, voiceSampleKey: request.voiceSampleKey });
      const spoken = await video.makeSynthesize(workDir, ownVoiceName)(narration, voice.id, request.language);
      wav = await readFile(spoken.wavPath);
      seconds = spoken.seconds;
      parseWav(wav);
    } catch (err) {
      if (err instanceof VoiceError) return failed(buildId, err.code, err.message.slice(0, 500));
      deps.log(`build ${buildId} could not be narrated: ${diagnostic(err)}`);
      return failed(buildId, "RENDER_FAILED", short(err));
    }
    try {
      await store.put(key, wav, WAV);
    } catch (err) {
      deps.log(`build ${buildId} could not be uploaded: ${diagnostic(err)}`);
      return failed(buildId, "UPLOAD_FAILED", short(err));
    }
    return {
      type: "completed",
      event: {
        buildId,
        files: [{ role: "audio", key, contentType: WAV, bytes: wav.byteLength }],
        durationSeconds: seconds,
        // no scene bundle is involved
        rendererVersion: "unknown",
      },
    };
  } finally {
    await rm(workDir, { recursive: true, force: true }).catch(() => undefined);
  }
}
