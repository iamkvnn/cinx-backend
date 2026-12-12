import assert from "node:assert/strict";
import { chmod, mkdtemp, readFile, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { toWebVtt, timestamp } from "../src/subtitles/vtt.ts";
import { createSynthesize } from "../src/tts/index.ts";
import { GoogleTts } from "../src/tts/google.ts";
import { splitSentences } from "../src/tts/sentences.ts";
import { buildVoiceCatalog } from "../src/tts/voices.ts";
import { concatWav, makeWav, parseWav, silentWav, wavSeconds } from "../src/tts/wav.ts";
import { buildTimeline, framesFor, SCENE_PAD_SECONDS, SENTENCE_GAP_SECONDS } from "../src/video/timeline.ts";

const fmt = { sampleRate: 8000, channels: 1, bitsPerSample: 16 };
const noGoogle = { defaultVoice: "vi-vais1000", googleApiKey: "", googleCredentials: "" };

test("narration is split into sentences; decimals, ellipses and blank space do not make new ones", () => {
  assert.deepEqual(splitSentences("Indexes keep keys sorted. A lookup is O(log n)! Why?  Because pi is 3.14 ... roughly.", "en"), [
    "Indexes keep keys sorted.",
    "A lookup is O(log n)!",
    "Why?",
    "Because pi is 3.14 ... roughly.",
  ]);
  assert.deepEqual(splitSentences("Chỉ mục giúp tìm nhanh. Nó giữ khoá theo thứ tự!", "vi"), ["Chỉ mục giúp tìm nhanh.", "Nó giữ khoá theo thứ tự!"]);
  assert.deepEqual(splitSentences("  \n ", "en"), []);
  assert.deepEqual(splitSentences("One line\nsecond line", "en"), ["One line second line"]);
});

test("WebVTT cues carry the measured start and end of each sentence and escape markup", () => {
  assert.equal(timestamp(3725.5), "01:02:05.500");
  assert.equal(timestamp(0.0004), "00:00:00.000");
  const vtt = toWebVtt([
    { start: 0, end: 2.5, text: "Use <b> & go" },
    { start: 2.7, end: 4.123, text: "Second\nline" },
    { start: 5, end: 6, text: "   " },
  ]);
  assert.equal(vtt, "WEBVTT\n\n1\n00:00:00.000 --> 00:00:02.500\nUse &lt;b&gt; &amp; go\n\n2\n00:00:02.700 --> 00:00:04.123\nSecond line\n");
});

test("scene frames come from the audio length: ceil(seconds * 30), audio plus a pad", () => {
  assert.equal(framesFor(2.1), 63, "no frame lost to float error");
  assert.equal(framesFor(2.11), 64);
  const timeline = buildTimeline([
    { id: "a", sentences: [{ text: "One.", seconds: 1.5 }, { text: "Two.", seconds: 2 }], audioSeconds: 1.5 + SENTENCE_GAP_SECONDS + 2, hintSeconds: 20 },
    { id: "b", sentences: [{ text: "Three.", seconds: 1 }], audioSeconds: 1 },
    { id: "c", sentences: [], audioSeconds: 0 },
    { id: "d", sentences: [], audioSeconds: 0, hintSeconds: 5 },
  ]);
  const aFrames = Math.ceil((3.7 + SCENE_PAD_SECONDS) * 30 - 1e-6);
  assert.deepEqual(timeline.scenes.map((s) => s.durationInFrames), [aFrames, 48, 90, 150]);
  assert.equal(timeline.scenes[1].startSeconds, aFrames / 30);
  assert.equal(timeline.totalFrames, aFrames + 48 + 90 + 150);
  assert.equal(timeline.durationSeconds, timeline.totalFrames / 30);
  const starts = timeline.cues.map((c) => Math.round(c.start * 1000) / 1000);
  assert.deepEqual(starts, [0, 1.7, aFrames / 30]);
  assert.equal(timeline.cues[1].end, 1.7 + 2);
});

test("WAV parts are joined with silence between them, and a mismatch is refused", () => {
  const one = { ...fmt, data: Buffer.alloc(16000) };
  const two = { ...fmt, data: Buffer.alloc(8000) };
  const joined = concatWav([one, two], 0.5);
  assert.equal(wavSeconds(joined), 1 + 0.5 + 0.5);
  const roundTrip = parseWav(makeWav(joined));
  assert.equal(roundTrip.sampleRate, 8000);
  assert.equal(wavSeconds(roundTrip), 2);
  assert.throws(() => concatWav([one, { ...two, sampleRate: 22050 }]), /differ/);
  assert.throws(() => parseWav(Buffer.from("not a wav at all")), /not a WAV/);
  assert.equal(wavSeconds(silentWav(fmt, 0.25)), 0.25);
});

test("voices come only from the list: VieNeu's presets and Piper's vi-vais1000 always, Google's only when configured", () => {
  const plain = buildVoiceCatalog(noGoogle);
  assert.deepEqual(plain.list().map((v) => v.id), [
    "vieneu-mai-anh", "vieneu-minh-quan", "vieneu-ngoc-huyen", "vieneu-quang-son", "vieneu-thai-son", "vi-vais1000",
  ]);
  assert.equal(plain.resolve(null)?.id, "vi-vais1000", "the catalog's default is the configured one");
  assert.equal(buildVoiceCatalog({ ...noGoogle, defaultVoice: "vieneu-mai-anh" }).resolve(undefined)?.vieneuName, "Mai Anh");
  assert.equal(plain.resolve("google-vi-a"), null);
  assert.equal(plain.resolve("someone-else"), null);
  const withGoogle = buildVoiceCatalog({ ...noGoogle, googleApiKey: "k" });
  assert.equal(withGoogle.resolve("google-vi-a")?.engine, "google");
});

test("Piper runs as a child process: the sentence on stdin, the model and output file as arguments", async () => {
  const dir = await mkdtemp(join(tmpdir(), "fake-piper-"));
  const binary = join(dir, "piper");
  await writeFile(
    binary,
    `#!/usr/bin/env node
const fs = require("node:fs");
const args = process.argv.slice(2);
const out = args[args.indexOf("--output_file") + 1];
let text = "";
process.stdin.on("data", (d) => (text += d));
process.stdin.on("end", () => {
  fs.writeFileSync(out + ".args", JSON.stringify({ args, text }));
  const data = Buffer.alloc(22050 * 2);
  const h = Buffer.alloc(44);
  h.write("RIFF", 0); h.writeUInt32LE(36 + data.length, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20);
  h.writeUInt16LE(1, 22); h.writeUInt32LE(22050, 24); h.writeUInt32LE(44100, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34);
  h.write("data", 36); h.writeUInt32LE(data.length, 40);
  fs.writeFileSync(out, Buffer.concat([h, data]));
});
`,
  );
  await chmod(binary, 0o755);
  const synthesize = createSynthesize({ catalog: buildVoiceCatalog(noGoogle), tts: { piperBinary: binary, piperVoicesDir: "/voices", googleApiKey: "", googleCredentials: "" }, workDir: dir });
  const { wavPath, seconds } = await synthesize("Xin chào\nbạn.", "vi-vais1000", "vi");
  assert.equal(seconds, 1);
  const seen = JSON.parse(await readFile(`${wavPath}.args`, "utf8"));
  assert.deepEqual(seen.args, ["--model", "/voices/vi_VN-vais1000-medium.onnx", "--output_file", wavPath]);
  assert.equal(seen.text, "Xin chào bạn.\n");
  await assert.rejects(synthesize("x", "not-a-voice", "vi"), /not in the list/);
});

test("a missing Piper binary is a clear error", async () => {
  const dir = await mkdtemp(join(tmpdir(), "fake-piper-"));
  const synthesize = createSynthesize({ catalog: buildVoiceCatalog(noGoogle), tts: { piperBinary: join(dir, "nope"), piperVoicesDir: dir, googleApiKey: "", googleCredentials: "" }, workDir: dir });
  await assert.rejects(synthesize("hi", "vi-vais1000", "vi"), /piper is not installed/);
});

test("Google TTS: REST request shape with a key, and the answer's WAV is the sentence's audio (fake fetch, not the real service)", async () => {
  const seen: { url: string; headers: Record<string, string>; body: any }[] = [];
  const fetchFn = (async (url: string, init: { headers: Record<string, string>; body: string }) => {
    seen.push({ url, headers: init.headers, body: JSON.parse(init.body) });
    return new Response(JSON.stringify({ audioContent: makeWav({ ...fmt, data: Buffer.alloc(16000) }).toString("base64") }));
  }) as unknown as typeof fetch;
  const dir = await mkdtemp(join(tmpdir(), "google-tts-"));
  const tts = { piperBinary: "piper", piperVoicesDir: "/v", googleApiKey: "secret-key", googleCredentials: "" };
  const synthesize = createSynthesize({ catalog: buildVoiceCatalog({ ...noGoogle, ...tts }), tts, workDir: dir, fetchFn });
  const { seconds } = await synthesize("Xin chào.", "google-vi-a", "vi");
  assert.equal(seconds, 1);
  assert.equal(seen[0].url, "https://texttospeech.googleapis.com/v1/text:synthesize");
  assert.equal(seen[0].headers["x-goog-api-key"], "secret-key");
  assert.deepEqual(seen[0].body, { input: { text: "Xin chào." }, voice: { languageCode: "vi-VN", name: "vi-VN-Neural2-A" }, audioConfig: { audioEncoding: "LINEAR16", sampleRateHertz: 22050 } });
  const failing = new GoogleTts({ apiKey: "k", credentialsFile: "" }, (async () => new Response("quota", { status: 429 })) as unknown as typeof fetch);
  await assert.rejects(failing.synthesize("x", buildVoiceCatalog({ ...noGoogle, googleApiKey: "k" }).resolve("google-vi-a")!), /429/);
});
