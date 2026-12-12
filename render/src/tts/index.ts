import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import type { Config } from "../config.js";
import type { ObjectStore } from "../store.js";
import { GoogleTts } from "./google.js";
import { runPiper } from "./piper.js";
import { InvalidSample, trimSample } from "./sample.js";
import { prepareSpeechText } from "./text-prep.js";
import { VieneuClient, VieneuError } from "./vieneu.js";
import { makeWav, parseWav, wavSeconds } from "./wav.js";
import type { Voice, VoiceCatalog } from "./voices.js";

/** One sentence in, one WAV file out, and its measured length. The only door to speech: VieNeu by default, Piper or Google when asked for. */
export type Synthesize = (sentence: string, voice: string, language: string) => Promise<{ wavPath: string; seconds: number }>;

export interface SynthesizeOptions {
  catalog: VoiceCatalog;
  tts: Pick<Config["tts"], "piperBinary" | "piperVoicesDir" | "googleApiKey" | "googleCredentials">;
  /** Where the sentence WAVs are written; the build removes it afterwards. */
  workDir: string;
  piper?: typeof runPiper;
  fetchFn?: typeof fetch;
  /** The VieNeu server; without it a VieNeu voice cannot be spoken. */
  vieneu?: VieneuClient | null;
  /** The name `prepareVoice` enrolled the author's voice under; what the voice id `own` is spoken as. */
  ownVoiceName?: string;
}

/** `voice` is a voice id from the catalog (or `own`); `language` is the lesson's (`vi` or `en`): it picks the VieNeu text fixes and labels what Google is asked for. */
export function createSynthesize(opts: SynthesizeOptions): Synthesize {
  const { catalog, tts, workDir } = opts;
  const piper = opts.piper ?? runPiper;
  const google = tts.googleApiKey || tts.googleCredentials ? new GoogleTts({ apiKey: tts.googleApiKey, credentialsFile: tts.googleCredentials }, opts.fetchFn) : null;
  let counter = 0;

  return async (sentence, voiceId, language) => {
    const voice: Voice | null = catalog.resolve(voiceId);
    if (!voice) throw new Error(`voice ${voiceId} is not in the list`);
    const wavPath = join(workDir, `sentence-${++counter}.wav`);
    if (voice.engine === "vieneu") {
      if (!opts.vieneu) throw new Error("VieNeu is not configured");
      const name = voice.own ? opts.ownVoiceName : voice.vieneuName;
      if (!name) throw new Error("the own voice was not enrolled for this build");
      // the server's WAV announces no length: rewrite it so the file is a plain WAV everywhere downstream
      await writeFile(wavPath, makeWav(parseWav(await opts.vieneu.speak(prepareSpeechText(sentence, language), name))));
    } else if (voice.engine === "piper") {
      await piper({ binary: tts.piperBinary, model: join(tts.piperVoicesDir, voice.file as string), text: sentence, wavPath });
    } else {
      if (!google) throw new Error("Google TTS is not configured");
      await writeFile(wavPath, await google.synthesize(sentence, voice));
    }
    return { wavPath, seconds: wavSeconds(parseWav(await readFile(wavPath))) };
  };
}

/** A voice that cannot be made ready: the build answers with `code` and `message`. */
export class VoiceError extends Error {
  constructor(readonly code: "INVALID_REQUEST" | "RENDER_FAILED", message: string) {
    super(message);
  }
}

export interface PrepareDeps {
  vieneu: VieneuClient | null;
  store: Pick<ObjectStore, "get">;
  log(message: string): void;
}

/** What the server calls an author's voice for one build. A name only ever holds one build's sample. */
export const ownVoiceName = (buildId: string) => `own-${buildId.replace(/[^A-Za-z0-9_.-]/g, "-")}`.slice(0, 64);

/** The largest sample read from the bucket; VieNeu itself refuses more than 20 MB. */
const MAX_SAMPLE_BYTES = 20 * 1024 * 1024;

const SERVER_DOWN = "The VieNeu voice server is not available, so the lesson was not narrated (no other voice is used instead)";

/**
 * Makes the engine behind `voice` ready for one build, before anything is spoken. VieNeu: the server must answer and know the
 * preset (otherwise RENDER_FAILED, never a silent change of voice). `own`: the author's sample is read from the bucket, trimmed
 * to 8 s after its leading silence and enrolled under a per-build name (in the server's memory); the sample goes nowhere else.
 */
export async function prepareVoice(deps: PrepareDeps, voice: Voice, build: { buildId: string; voiceSampleKey?: string | null }): Promise<{ ownVoiceName?: string }> {
  if (voice.engine !== "vieneu") return {};
  if (!deps.vieneu) throw new VoiceError("RENDER_FAILED", "VieNeu is not configured on this worker");
  let known: string[];
  try {
    known = await deps.vieneu.voices();
  } catch (err) {
    deps.log(`build ${build.buildId}: ${(err as Error).message}`);
    throw new VoiceError("RENDER_FAILED", `${SERVER_DOWN}.`);
  }
  if (!voice.own) {
    if (!known.includes(voice.vieneuName as string)) throw new VoiceError("RENDER_FAILED", `The voice ${voice.id} is not on the VieNeu server.`);
    return {};
  }

  if (!build.voiceSampleKey) throw new VoiceError("INVALID_REQUEST", "voice own needs a voiceSampleKey");
  let raw: Uint8Array;
  try {
    raw = await deps.store.get(build.voiceSampleKey);
  } catch (err) {
    deps.log(`build ${build.buildId}: the voice sample could not be read: ${(err as Error)?.name ?? "error"}`);
    throw new VoiceError("RENDER_FAILED", "The voice sample could not be read from storage.");
  }
  if (raw.byteLength > MAX_SAMPLE_BYTES) throw new VoiceError("INVALID_REQUEST", "the voice sample is larger than 20 MB");
  let clip: Buffer;
  try {
    clip = trimSample(raw);
  } catch (err) {
    if (err instanceof InvalidSample) throw new VoiceError("INVALID_REQUEST", err.message);
    throw err;
  }
  const name = ownVoiceName(build.buildId);
  try {
    await deps.vieneu.enrol(name, clip);
  } catch (err) {
    deps.log(`build ${build.buildId}: ${(err as Error).message}`);
    throw new VoiceError("RENDER_FAILED", err instanceof VieneuError && err.kind === "unreachable" ? `${SERVER_DOWN}.` : "The VieNeu server could not use the voice sample.");
  }
  return { ownVoiceName: name };
}

export { buildVoiceCatalog, OWN_VOICE_ID } from "./voices.js";
export type { Voice, VoiceCatalog } from "./voices.js";
export { VieneuClient, VieneuError } from "./vieneu.js";
