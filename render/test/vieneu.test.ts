import assert from "node:assert/strict";
import { mkdtemp, readFile, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { runBuild, type BuildDeps } from "../src/build.ts";
import { parseRequest } from "../src/request.ts";
import { createSynthesize, ownVoiceName, prepareVoice } from "../src/tts/index.ts";
import { InvalidSample, MAX_SAMPLE_SECONDS, trimSample } from "../src/tts/sample.ts";
import { prepareSpeechText } from "../src/tts/text-prep.ts";
import { VieneuClient } from "../src/tts/vieneu.ts";
import { buildVoiceCatalog } from "../src/tts/voices.ts";
import { makeWav, parseWav, silentWav, wavSeconds } from "../src/tts/wav.ts";
import type { BuildResult, LessonBuildRequested } from "../src/types.ts";
import { baseRequest, contractValidators, fakeDeps, requestBody, videoRequest } from "./fixtures.ts";

const validators = contractValidators();
const codeOf = (r: BuildResult) => (r.type === "failed" ? r.event.code : "completed");
const URL = "http://vieneu:8000";
const SAMPLE_KEY = "voice-samples/u-1/own.wav";

/** 16-bit mono PCM: `silence` seconds of nothing, then `tone` seconds of a loud sine. */
function recording({ silence = 0, tone = 5, rate = 16000, channels = 1 } = {}) {
  const frames = Math.round((silence + tone) * rate);
  const data = Buffer.alloc(frames * channels * 2);
  for (let i = Math.round(silence * rate); i < frames; i++) {
    const v = Math.round(12000 * Math.sin((2 * Math.PI * 220 * i) / rate));
    for (let c = 0; c < channels; c++) data.writeInt16LE(v, (i * channels + c) * 2);
  }
  return makeWav({ sampleRate: rate, channels, bitsPerSample: 16, data });
}

interface Seen { method: string; path: string; headers: Record<string, string>; json?: any; form?: { name: string; denoise: string; fileBytes: number; fileType: string; file: Buffer } }

/** A stand-in for VieNeu's server: the endpoints and answers of apps/openai_speech.py; speech is `input.length / 10` seconds at 48 kHz. */
function fakeVieneu(opts: { down?: boolean; speechStatus?: number[]; enrolStatus?: number } = {}) {
  const seen: Seen[] = [];
  const statuses = [...(opts.speechStatus ?? [])];
  const enrolled = new Set<string>();
  const fetchFn = (async (input: string, init: RequestInit = {}) => {
    const url = new globalThis.URL(input);
    const headers = Object.fromEntries(Object.entries((init.headers ?? {}) as Record<string, string>));
    const row: Seen = { method: init.method ?? "GET", path: url.pathname, headers };
    seen.push(row);
    if (opts.down) throw Object.assign(new TypeError("fetch failed"), { cause: { code: "ECONNREFUSED" } });
    if (url.origin !== URL) throw new Error(`unexpected host ${url.origin}`);
    const json = (body: unknown, status = 200, extra: Record<string, string> = {}) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", ...extra } });
    if (row.method === "GET" && url.pathname === "/v1/voices") {
      const presets = [["Mai Anh", []], ["Hải Đăng", ["Minh Quân", "Minh Quân Pro"]], ["Ngọc Huyền", []], ["Quang Sơn", []], ["Thùy Dung", []], ["Thái Sơn", []]] as const;
      return json({ object: "list", data: [...presets.map(([id, aliases]) => ({ id, name: id, aliases })), ...[...enrolled].map((id) => ({ id, name: id, aliases: [] }))] });
    }
    if (row.method === "POST" && url.pathname === "/v1/voices") {
      const form = init.body as FormData;
      const file = form.get("file") as File;
      const name = String(form.get("name"));
      row.form = { name, denoise: String(form.get("denoise")), fileBytes: file.size, fileType: file.type, file: Buffer.from(await file.arrayBuffer()) };
      if (opts.enrolStatus) return json({ error: { message: "could not enroll voice: bad clip" } }, opts.enrolStatus);
      if (["Mai Anh", "Hải Đăng", "Minh Quân"].includes(name)) return json({ error: { message: `'${name}' is a built-in voice; choose another name` } }, 409);
      enrolled.add(name);
      return json({ id: name, name, description: "" });
    }
    if (row.method === "POST" && url.pathname === "/v1/audio/speech") {
      row.json = JSON.parse(init.body as string);
      const status = statuses.shift();
      if (status === 429) return json({ error: { message: "server busy" } }, 429, { "retry-after": "1" });
      if (status) return json({ error: { message: "boom" } }, status);
      const voice = row.json.voice as string;
      if (!["Mai Anh", "Hải Đăng", "Minh Quân", "Ngọc Huyền", "Quang Sơn", "Thùy Dung", "Thái Sơn"].includes(voice) && !enrolled.has(voice)) return json({ error: { message: `unknown voice '${voice}'` } }, 400);
      const wav = makeWav(silentWav({ sampleRate: 48000, channels: 1, bitsPerSample: 16 }, (row.json.input as string).length / 10));
      wav.writeUInt32LE(0xffffffff, 4); // the server's header claims an unknown length
      wav.writeUInt32LE(0xffffffff, 40);
      return new Response(wav, { headers: { "content-type": "audio/wav" } });
    }
    return new Response("not found", { status: 404 });
  }) as unknown as typeof fetch;
  return { fetchFn, seen, enrolled, speech: () => seen.filter((s) => s.path === "/v1/audio/speech") };
}

/** A build deps whose speech goes through the real VieNeu client and `prepareVoice`, against `fakeVieneu` and a fake bucket. */
function vieneuBuild(server = fakeVieneu(), objects: Record<string, Uint8Array> = {}) {
  const base = fakeDeps();
  const logs: string[] = [];
  const client = new VieneuClient({ url: URL, apiKey: "", timeoutMs: 5000 }, server.fetchFn, async () => {});
  const voices = buildVoiceCatalog({ defaultVoice: "vieneu-mai-anh", googleApiKey: "", googleCredentials: "" });
  const store = base.deps.store;
  store.get = async (key) => {
    const o = objects[key];
    if (!o) throw new Error(`no object ${key}`);
    return o;
  };
  const tts = { piperBinary: "piper", piperVoicesDir: "/v", googleApiKey: "", googleCredentials: "" };
  const piper = async ({ wavPath }: { wavPath: string }) => writeFile(wavPath, makeWav(silentWav({ sampleRate: 22050, channels: 1, bitsPerSample: 16 }, 1)));
  const deps: BuildDeps = {
    ...base.deps,
    log: (m) => logs.push(m),
    video: {
      ...base.deps.video,
      voices,
      prepareVoice: (voice, build) => prepareVoice({ vieneu: client, store, log: (m) => logs.push(m) }, voice, build),
      makeSynthesize: (workDir, own) => createSynthesize({ catalog: voices, tts, workDir, vieneu: client, ownVoiceName: own, piper }),
    },
  };
  return { ...base, deps, server, logs, client };
}

const voiceSample = (over: Partial<LessonBuildRequested> = {}): LessonBuildRequested => ({
  ...baseRequest,
  kind: "VOICE_SAMPLE",
  language: "vi",
  voice: "own",
  voiceSampleKey: SAMPLE_KEY,
  scenes: [{ ...baseRequest.scenes[0], narration: "Xin chào, đây là giọng của tôi." }],
  outputKeys: { audio: "ai-builds/b-1/voice-sample.wav" },
  ...over,
});

test("a preset voice is spoken through POST /v1/audio/speech with the server's own name for it", async () => {
  const t = vieneuBuild();
  const result = await runBuild(videoRequest({ language: "en", voice: "vieneu-minh-quan" }), t.deps);
  assert.equal(result.type, "completed", JSON.stringify(result.event));
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));
  const speech = t.server.speech();
  assert.equal(speech.length, 3);
  assert.deepEqual(speech[0].json, { model: "vieneu-v3-turbo", voice: "Minh Quân", input: "Indexes keep keys sorted.", response_format: "wav" });
  assert.equal(speech[0].headers["content-type"], "application/json");
  assert.ok(t.server.seen.every((s) => s.path !== "/v1/voices" || s.method === "GET"), "a preset enrols nothing");
  const [job] = t.jobs;
  // the server's 48 kHz WAV (unknown length in its header) was measured: scene 1 is 25 + 17 chars -> 2.5 s + 0.2 + 1.7 s + 0.6 pad
  assert.equal(job.inputProps.scenes[0].durationInFrames, 150);
});

test("a VieNeu voice speaks both languages; a Vietnamese Piper voice still refuses English", async () => {
  const t = vieneuBuild();
  for (const language of ["vi", "en"] as const) {
    const result = await runBuild(videoRequest({ language, voice: "vieneu-mai-anh" }), t.deps);
    assert.equal(result.type, "completed", language);
  }
  const piperEn = await runBuild(videoRequest({ language: "en", voice: "vi-vais1000" }), t.deps);
  assert.equal(piperEn.type, "failed");
  assert.equal(codeOf(piperEn), "INVALID_REQUEST");
});

test("no voice means the configured default, here VieNeu's Mai Anh", async () => {
  const t = vieneuBuild();
  await runBuild(videoRequest({ voice: null }), t.deps);
  assert.equal(t.server.speech()[0].json.voice, "Mai Anh");
});

test("the narration is prepared for VieNeu per language, while the subtitles keep the author's words", async () => {
  const puts: string[] = [];
  const t = vieneuBuild();
  const put = t.deps.store.put;
  t.deps.store.put = async (key, body, type) => { puts.push(Buffer.from(body).toString()); return put(key, body, type); };
  const request = videoRequest({ language: "en", voice: "vieneu-mai-anh", scenes: [{ ...baseRequest.scenes[0], narration: "SELECT uses the B-Tree and SQL." }] });
  await runBuild(request, t.deps);
  assert.equal(t.server.speech()[0].json.input, "select uses the bee tree and SQL.");
  assert.ok(puts.some((p) => p.includes("SELECT uses the B-Tree and SQL.")));
});

test("own voice: the sample is read from the bucket, trimmed to 8 s, enrolled under a per-build name, then spoken; it goes nowhere else", async () => {
  const sample = recording({ silence: 2, tone: 12 });
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: sample });
  const result = await runBuild(videoRequest({ voice: "own", voiceSampleKey: SAMPLE_KEY }), t.deps);
  assert.equal(result.type, "completed", JSON.stringify(result.event));
  assert.deepEqual(t.server.seen.map((s) => `${s.method} ${s.path}`), ["GET /v1/voices", "POST /v1/voices", "POST /v1/audio/speech", "POST /v1/audio/speech", "POST /v1/audio/speech"]);
  const enrol = t.server.seen[1].form!;
  assert.equal(enrol.name, "own-b-1");
  assert.equal(enrol.denoise, "true");
  assert.equal(enrol.fileType, "audio/wav");
  const sent = parseWav(enrol.file);
  assert.ok(wavSeconds(sent) <= MAX_SAMPLE_SECONDS + 1e-6 && wavSeconds(sent) > 7.9, `sent ${wavSeconds(sent)} s`);
  assert.ok(t.server.speech().every((s) => s.json.voice === "own-b-1"));
  // the only requests are to the VieNeu server; the bucket sees the MP4 and the VTT, never the sample or a copy of it
  assert.deepEqual(t.uploads.map((u) => u.key), ["ai-builds/b-1/lesson.mp4", "ai-builds/b-1/lesson.vtt"]);
  assert.equal(t.logs.some((l) => l.includes(SAMPLE_KEY)), false, "the sample's key is never logged");
  assert.ok(t.hosted.every((h) => !h.sceneIds.includes("own")), "the sample is not served by the audio host");
});

test("own voice without a voiceSampleKey is INVALID_REQUEST, for a video and for a voice sample, before the server is called", async () => {
  const t = vieneuBuild();
  const video = await runBuild(videoRequest({ voice: "own", voiceSampleKey: null }), t.deps);
  assert.deepEqual([video.type, codeOf(video)], ["failed", "INVALID_REQUEST"]);
  const sample = await runBuild(voiceSample({ voiceSampleKey: undefined }), t.deps);
  assert.deepEqual([sample.type, codeOf(sample)], ["failed", "INVALID_REQUEST"]);
  assert.match((sample.event as { message: string }).message, /voiceSampleKey/);
  assert.equal(t.server.seen.length, 0);
});

test("a sample that is not WAV PCM is INVALID_REQUEST and is never sent to the server", async () => {
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: Buffer.from("ID3\u0004 this is an mp3, not a wav") });
  const result = await runBuild(voiceSample(), t.deps);
  assert.deepEqual([result.type, codeOf(result)], ["failed", "INVALID_REQUEST"]);
  assert.ok(t.server.seen.every((s) => s.method === "GET"), "nothing was enrolled or spoken");
});

test("a sample that cannot be read from the bucket is RENDER_FAILED", async () => {
  const t = vieneuBuild();
  const result = await runBuild(voiceSample(), t.deps);
  assert.deepEqual([result.type, codeOf(result)], ["failed", "RENDER_FAILED"]);
  assert.match((result.event as { message: string }).message, /could not be read/);
});

test("VOICE_SAMPLE speaks scenes[0].narration once and completes with one audio file, no video and no PDF", async () => {
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: recording({ tone: 5 }) });
  const result = await runBuild(voiceSample({ scenes: [{ ...baseRequest.scenes[0], narration: "Xin chào, đây là giọng của tôi. Cảm ơn bạn." }, { ...baseRequest.scenes[1], narration: "never spoken" }] }), t.deps);
  assert.equal(result.type, "completed", JSON.stringify(result.event));
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));
  assert.equal(t.server.speech().length, 1, "one speech request for the whole narration");
  assert.equal(t.server.speech()[0].json.input, "Xin chào, đây là giọng của tôi. Cảm ơn bạn.");
  const [audio] = t.uploads;
  assert.equal(t.uploads.length, 1);
  assert.deepEqual([audio.key, audio.contentType], ["ai-builds/b-1/voice-sample.wav", "audio/wav"]);
  const event = result.event as { files: unknown[]; durationSeconds: number };
  assert.deepEqual(event.files, [{ role: "audio", key: "ai-builds/b-1/voice-sample.wav", contentType: "audio/wav", bytes: audio.bytes }]);
  assert.equal(event.durationSeconds, "Xin chào, đây là giọng của tôi. Cảm ơn bạn.".length / 10);
  assert.equal(t.jobs.length, 0, "no Remotion");
  assert.equal(t.rendered.length, 0, "no PDF");
});

test("the uploaded sample WAV is a plain WAV: the server's unknown-length header is rewritten", async () => {
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: recording({ tone: 5 }) });
  let body = Buffer.alloc(0);
  t.deps.store.put = async (_key, b) => { body = Buffer.from(b); };
  await runBuild(voiceSample(), t.deps);
  assert.equal(body.readUInt32LE(4), body.length - 8);
  assert.equal(body.readUInt32LE(40), body.length - 44);
});

test("VOICE_SAMPLE needs voice own and a narration", async () => {
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: recording() });
  const preset = await runBuild(voiceSample({ voice: "vieneu-mai-anh" }), t.deps);
  assert.deepEqual([preset.type, codeOf(preset)], ["failed", "INVALID_REQUEST"]);
  const empty = await runBuild(voiceSample({ scenes: [{ ...baseRequest.scenes[0], narration: "  " }] }), t.deps);
  assert.deepEqual([empty.type, codeOf(empty)], ["failed", "INVALID_REQUEST"]);
});

test("VOICE_SAMPLE's upload failing is UPLOAD_FAILED", async () => {
  const t = vieneuBuild(fakeVieneu(), { [SAMPLE_KEY]: recording() });
  t.deps.store.put = async () => { throw new Error("no space"); };
  const result = await runBuild(voiceSample(), t.deps);
  assert.deepEqual([result.type, codeOf(result)], ["failed", "UPLOAD_FAILED"]);
});

test("the VieNeu server down at the start of a VIDEO build is RENDER_FAILED with a clear message, and no other voice is used", async () => {
  const server = fakeVieneu({ down: true });
  const t = vieneuBuild(server);
  const result = await runBuild(videoRequest({ voice: "vieneu-mai-anh" }), t.deps);
  assert.equal(result.type, "failed");
  assert.equal(codeOf(result), "RENDER_FAILED");
  const message = (result.event as { message: string }).message;
  assert.match(message, /VieNeu voice server is not available/);
  assert.match(message, /no other voice is used/);
  assert.ok(validators.failed(result.event), JSON.stringify(validators.failed.errors));
  assert.equal(t.jobs.length, 0);
  assert.equal(t.uploads.length, 0);
  assert.deepEqual(server.seen.map((s) => s.path), ["/v1/voices"], "one reachability check, nothing spoken");
});

test("the same outage does not touch an explicit vi-vais1000 (Piper) build", async () => {
  const server = fakeVieneu({ down: true });
  const t = vieneuBuild(server);
  const result = await runBuild(videoRequest({ voice: "vi-vais1000" }), t.deps);
  assert.equal(result.type, "completed");
  assert.equal(server.seen.length, 0);
});

test("the server going down in the middle of a build is RENDER_FAILED, not a change of voice", async () => {
  const t = vieneuBuild(fakeVieneu({ speechStatus: [0, 500] }));
  const result = await runBuild(videoRequest({ voice: "vieneu-mai-anh" }), t.deps);
  assert.deepEqual([result.type, codeOf(result)], ["failed", "RENDER_FAILED"]);
});

test("an own voice cannot be enrolled when the server is down, and a refused enrolment is RENDER_FAILED without echoing the server's reason", async () => {
  const down = vieneuBuild(fakeVieneu({ down: true }), { [SAMPLE_KEY]: recording() });
  const r1 = await runBuild(voiceSample(), down.deps);
  assert.deepEqual([r1.type, codeOf(r1)], ["failed", "RENDER_FAILED"]);
  const refused = vieneuBuild(fakeVieneu({ enrolStatus: 400 }), { [SAMPLE_KEY]: recording() });
  const r2 = await runBuild(voiceSample(), refused.deps);
  assert.deepEqual([r2.type, codeOf(r2)], ["failed", "RENDER_FAILED"]);
  assert.match((r2.event as { message: string }).message, /could not use the voice sample/);
});

test("a busy server (429) is retried after its Retry-After, other failures are not", async () => {
  const server = fakeVieneu({ speechStatus: [429, 429] });
  const waits: number[] = [];
  const client = new VieneuClient({ url: URL }, server.fetchFn, async (ms) => { waits.push(ms); });
  const wav = await client.speak("Xin chào.", "Mai Anh");
  assert.equal(parseWav(wav).sampleRate, 48000);
  assert.deepEqual(waits, [1000, 1000]);
  assert.equal(server.speech().length, 3);
  const failing = fakeVieneu({ speechStatus: [400] });
  await assert.rejects(new VieneuClient({ url: URL }, failing.fetchFn).speak("x", "Mai Anh"), /speech answered 400: boom/);
  assert.equal(failing.speech().length, 1);
});

test("the API key is sent as a bearer token when one is configured", async () => {
  const server = fakeVieneu();
  await new VieneuClient({ url: URL, apiKey: "k-1" }, server.fetchFn).voices();
  assert.equal(server.seen[0].headers.authorization, "Bearer k-1");
  const open = fakeVieneu();
  await new VieneuClient({ url: URL }, open.fetchFn).voices();
  assert.equal("authorization" in open.seen[0].headers, false);
});

test("re-enrolling a name replaces it and a built-in name is refused (409), as the server's source says", async () => {
  const server = fakeVieneu();
  const client = new VieneuClient({ url: URL }, server.fetchFn);
  await client.enrol("own-b-1", recording());
  await client.enrol("own-b-1", recording());
  assert.deepEqual([...server.enrolled], ["own-b-1"]);
  await assert.rejects(client.enrol("Mai Anh", recording()), /409/);
});

test("a per-build voice name stays inside the server's name rule and its length", () => {
  assert.equal(ownVoiceName("0c1e2f3a-aaaa-bbbb-cccc-1234567890ab"), "own-0c1e2f3a-aaaa-bbbb-cccc-1234567890ab");
  const odd = ownVoiceName(`é/ ${"x".repeat(100)}`);
  assert.match(odd, /^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$/);
  assert.ok(odd.length <= 64);
});

test("a build's request may carry voiceSampleKey, and VOICE_SAMPLE needs outputKeys.audio", () => {
  const request = voiceSample();
  assert.ok(validators.requested(request), JSON.stringify(validators.requested.errors));
  assert.equal(parseRequest(requestBody({ ...request })).voiceSampleKey, SAMPLE_KEY);
  assert.throws(() => parseRequest(requestBody({ ...request, outputKeys: { pdf: "x.pdf" } })), /outputKeys\.audio is missing for VOICE_SAMPLE/);
  assert.throws(() => parseRequest(requestBody({ ...request, voiceSampleKey: "" })), /voiceSampleKey/);
});

test("trimSample drops the leading silence and keeps at most 8 s", () => {
  const out = parseWav(trimSample(recording({ silence: 3, tone: 12 })));
  assert.equal(wavSeconds(out), 8);
  assert.ok(Math.abs(out.data.readInt16LE(Math.round(0.04 * 16000) * 2)) > 0 || Math.abs(out.data.readInt16LE(Math.round(0.05 * 16000) * 2)) > 0, "speech starts within 50 ms");
  const short = parseWav(trimSample(recording({ silence: 1, tone: 4 })));
  assert.ok(Math.abs(wavSeconds(short) - 4.05) < 0.01, `${wavSeconds(short)}`);
  assert.equal(wavSeconds(parseWav(trimSample(recording({ tone: 20 }), 5))), 5, "the limit is a parameter");
  const stereo = parseWav(trimSample(recording({ silence: 1, tone: 10, channels: 2 })));
  assert.equal(stereo.channels, 2);
  assert.equal(wavSeconds(stereo), 8);
});

test("trimSample refuses what cannot be a voice: not WAV, not PCM16, silent, too short", () => {
  assert.throws(() => trimSample(Buffer.from("not a wav at all")), InvalidSample);
  const pcm8 = makeWav({ sampleRate: 16000, channels: 1, bitsPerSample: 8, data: Buffer.alloc(32000, 128) });
  assert.throws(() => trimSample(pcm8), /16-bit/);
  const float = Buffer.from(recording());
  float.writeUInt16LE(3, 20);
  assert.throws(() => trimSample(float), /PCM/);
  assert.throws(() => trimSample(makeWav(silentWav({ sampleRate: 16000, channels: 1, bitsPerSample: 16 }, 4))), /silent/);
  assert.throws(() => trimSample(recording({ silence: 2, tone: 0.5 })), /less than 1 second/);
});

test("text preparation: shouted ordinary words are lowercased, listed acronyms and initialisms stay", () => {
  assert.equal(prepareSpeechText("Use SELECT and INDEX, not FULL scans.", "en"), "Use select and index, not full scans.");
  assert.equal(prepareSpeechText("SQL, API, CPU, GPU, HTTP, HTTPS, JSON, HTML, CSS, URL, JWT, SDK, IDE, CLI, RAM, SSD, AWS, CI, CD", "en"), "SQL, API, CPU, GPU, HTTP, HTTPS, JSON, HTML, CSS, URL, JWT, SDK, IDE, CLI, RAM, SSD, AWS, CI, CD");
  assert.equal(prepareSpeechText("MVCC and ACID", "en"), "MVCC and acid", "no vowel means an initialism");
  assert.equal(prepareSpeechText("UTF8, IPV4, an AB pair, ĐIỀU KIỆN, NULLable", "vi"), "UTF8, IPV4, an AB pair, ĐIỀU KIỆN, NULLable", "digits, short tokens, other letters and mixed case are untouched");
  assert.equal(prepareSpeechText("Dùng SELECT với JOIN", "vi"), "Dùng select với join");
});

test("text preparation: the lexicon replaces whole words per language", () => {
  assert.equal(prepareSpeechText("Một B-Tree và một B-tree.", "vi"), "Một bi tri và một bi tri.");
  assert.equal(prepareSpeechText("A B-Tree and a B-tree.", "en"), "A bee tree and a bee tree.");
  assert.equal(prepareSpeechText("The B-Trees and aB-Tree stay", "en"), "The B-Trees and aB-Tree stay", "only the whole word");
  assert.equal(prepareSpeechText("B-Tree", "fr"), "B-Tree", "a language with no entries is untouched");
});

test("text preparation is easy to extend: another lexicon, longest term first, replacement taken literally", () => {
  const lexicon = { acronyms: ["ORM"], replacements: { en: { "Redis": "red iss", "Redis Cluster": "red iss cluster", "a.b": "$&" } } };
  assert.equal(prepareSpeechText("ORM and DOGS: Redis Cluster, Redis, a.b", "en", lexicon), "ORM and dogs: red iss cluster, red iss, $&");
});

test("the real file lexicon has the first entries and the acronym list", async () => {
  const lex = JSON.parse(await readFile(new globalThis.URL("../src/tts/lexicon.json", import.meta.url), "utf8"));
  // "Postgres sequel" was the spelling Whisper heard as PostgreSQL in all three voices (check/tts-compare/fix)
  assert.deepEqual(lex.replacements.vi, { "B-Tree": "bi tri", "B-tree": "bi tri", PostgreSQL: "Postgres sequel", Postgresql: "Postgres sequel" });
  assert.deepEqual(lex.replacements.en, { "B-Tree": "bee tree", "B-tree": "bee tree", PostgreSQL: "Postgres sequel", Postgresql: "Postgres sequel" });
  assert.ok(["SQL", "API", "CPU", "GPU", "HTTP", "HTTPS", "JSON", "HTML", "CSS", "URL", "JWT", "SDK", "IDE", "CLI", "RAM", "SSD", "AWS", "CI", "CD"].every((a) => lex.acronyms.includes(a)));
});

test("a VieNeu voice with no server configured fails clearly at the synthesize door", async () => {
  const dir = await mkdtemp(join(tmpdir(), "vieneu-none-"));
  const tts = { piperBinary: "piper", piperVoicesDir: "/v", googleApiKey: "", googleCredentials: "" };
  const catalog = buildVoiceCatalog({ defaultVoice: "vieneu-mai-anh", googleApiKey: "", googleCredentials: "" });
  await assert.rejects(createSynthesize({ catalog, tts, workDir: dir })("hi", "vieneu-mai-anh", "en"), /VieNeu is not configured/);
  await assert.rejects(createSynthesize({ catalog, tts, workDir: dir, vieneu: new VieneuClient({ url: URL }, fakeVieneu().fetchFn) })("hi", "own", "en"), /not enrolled/);
});
