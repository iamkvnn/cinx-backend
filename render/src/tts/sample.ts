import { makeWav, parseWav } from "./wav.js";

/** VieNeu enrols 3-8 s of reference speech; more only slows enrolment and a longer clip is not cloned better. */
export const MAX_SAMPLE_SECONDS = 8;
/** Less speech than this cannot carry a voice; the author is asked to record again (UC-AIC-07 2b). */
export const MIN_SAMPLE_SECONDS = 1;
const LEAD_IN_SECONDS = 0.05;

/** The sample cannot be used as it is: not a 16-bit PCM WAV, silent, or too short. The build answers INVALID_REQUEST. */
export class InvalidSample extends Error {}

/**
 * Cuts the author's recording to what VieNeu enrols: drops the leading silence (a quiet start wastes the seconds the model
 * hears), keeps 50 ms before the first sound, and stops after `maxSeconds`. Pure WAV work on 16-bit PCM, any channel count.
 */
export function trimSample(input: Uint8Array, maxSeconds = MAX_SAMPLE_SECONDS): Buffer {
  const buf = Buffer.from(input.buffer, input.byteOffset, input.byteLength);
  let wav: ReturnType<typeof parseWav>;
  try {
    wav = parseWav(buf);
  } catch (err) {
    throw new InvalidSample(`the voice sample is not a PCM WAV file (${(err as Error).message})`);
  }
  if (wav.bitsPerSample !== 16 || wav.channels < 1) throw new InvalidSample("the voice sample must be 16-bit PCM WAV");
  const { sampleRate, channels, data } = wav;
  const frameBytes = channels * 2;
  const frames = Math.floor(data.length / frameBytes);
  const loudness = (frame: number) => {
    let peak = 0;
    for (let c = 0; c < channels; c++) peak = Math.max(peak, Math.abs(data.readInt16LE(frame * frameBytes + c * 2)));
    return peak;
  };
  let peak = 0;
  for (let i = 0; i < frames; i++) peak = Math.max(peak, loudness(i));
  if (peak === 0) throw new InvalidSample("the voice sample is silent");
  const threshold = Math.max(200, peak * 0.05);
  let first = 0;
  while (first < frames && loudness(first) < threshold) first++;
  const start = Math.max(0, first - Math.round(LEAD_IN_SECONDS * sampleRate));
  const end = Math.min(frames, start + Math.round(maxSeconds * sampleRate));
  if ((end - start) / sampleRate < MIN_SAMPLE_SECONDS) throw new InvalidSample(`the voice sample has less than ${MIN_SAMPLE_SECONDS} second of speech`);
  return makeWav({ sampleRate, channels, bitsPerSample: 16, data: data.subarray(start * frameBytes, end * frameBytes) });
}
