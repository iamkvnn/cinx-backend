import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { writeFile, mkdtemp } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { runBuild } from "../src/build.ts";
import { HttpAudioHost } from "../src/video/audio-host.ts";
import { CancelRegistry } from "../src/video/cancel.ts";
import { contractValidators, fakeDeps, SPEECH_RATE, videoRequest } from "./fixtures.ts";

const validators = contractValidators();

test("a VIDEO build speaks each sentence, renders from the scenes' frames and completes with the MP4 and the VTT", async () => {
  const { deps, uploads, spoken, jobs, hosted } = fakeDeps();
  const result = await runBuild(videoRequest(), deps);
  assert.deepEqual(spoken, ["Indexes keep keys sorted.", "A lookup is fast.", "Create one with a single statement."]);
  assert.equal(result.type, "completed");
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));

  // scene 1: 25 + 17 chars at 10/s plus a 0.2 s gap plus a 0.6 s pad = 5.0 s -> 150 frames; scene 2: 3.5 s + 0.6 s -> 123
  const [job] = jobs;
  assert.deepEqual(job.inputProps.scenes.map((s) => s.durationInFrames), [150, 123]);
  assert.equal(job.totalFrames, 273);
  assert.equal(job.inputProps.lessonTitle, "Indexes in MySQL");
  assert.equal(job.inputProps.language, "vi");
  assert.deepEqual(job.inputProps.audio, [
    { sceneId: "s1", src: "http://worker/audio/b-1/s1.wav" },
    { sceneId: "s2", src: "http://worker/audio/b-1/s2.wav" },
  ]);
  assert.equal(job.inputProps.scenes[0].heading, "Why indexes help", "scenes keep their own fields");

  const files = (result.event as { files: unknown[] }).files;
  assert.deepEqual(files, [
    { role: "video", key: "ai-builds/b-1/lesson.mp4", contentType: "video/mp4", bytes: 4096 },
    { role: "subtitles", key: "ai-builds/b-1/lesson.vtt", contentType: "text/vtt", bytes: uploads.find((u) => u.key.endsWith(".vtt"))!.bytes },
  ]);
  assert.equal((result.event as { durationSeconds: number }).durationSeconds, 9.1);
  assert.deepEqual(uploads.map((u) => [u.key, u.contentType]), [["ai-builds/b-1/lesson.mp4", "video/mp4"], ["ai-builds/b-1/lesson.vtt", "text/vtt"]]);
  assert.deepEqual(hosted.map((h) => [h.buildId, h.sceneIds, h.stopped]), [["b-1", ["s1", "s2"], true]], "audio is served only while the build runs");
  assert.equal(existsSync(job.outputLocation), false, "the scratch directory is removed");
});

test("the subtitles carry each sentence's measured start and end", async () => {
  const puts: { key: string; text: string }[] = [];
  const { deps } = fakeDeps();
  const put = deps.store.put;
  deps.store.put = async (key, body, type) => { puts.push({ key, text: Buffer.from(body).toString() }); return put(key, body, type); };
  await runBuild(videoRequest(), deps);
  const vtt = puts.find((p) => p.key.endsWith(".vtt"))!.text;
  assert.equal(
    vtt,
    "WEBVTT\n\n" +
      "1\n00:00:00.000 --> 00:00:02.500\nIndexes keep keys sorted.\n\n" +
      "2\n00:00:02.700 --> 00:00:04.400\nA lookup is fast.\n\n" +
      `3\n00:00:05.000 --> 00:00:08.500\nCreate one with a single statement.\n`,
  );
  assert.equal(SPEECH_RATE, 10);
});

test("progress is published at most every 5 seconds, with percent and rendered seconds, before the build completes", async () => {
  const { deps, progress, clock } = fakeDeps({}, {
    renderer: {
      render: async (job) => {
        for (const frames of [30, 60, 90, 150, job.totalFrames]) {
          clock.ms += 2000;
          job.onProgress({ progress: frames / job.totalFrames, renderedFrames: frames });
        }
        await writeFile(job.outputLocation, Buffer.alloc(10));
      },
    },
  });
  const result = await runBuild(videoRequest(), deps);
  assert.equal(result.type, "completed");
  // speech progress passes first (the clock has not moved); then t=2s and 4s are inside the window, t=6s is sent, and 8s and 10s fall inside the next window
  assert.deepEqual(progress.map((p) => [p.percent, p.renderedSeconds]), [[5, 0], [10 + Math.floor((89 * 90) / 273), 3]]);
  for (const p of progress) assert.ok(validators.progress(p), JSON.stringify(validators.progress.errors));
});

test("a progress that cannot be sent never fails the build", async () => {
  const { deps } = fakeDeps({}, { progress: () => { throw new Error("broker down"); } });
  assert.equal((await runBuild(videoRequest(), deps)).type, "completed");
});

test("a voice outside the list is INVALID_REQUEST before anything is spoken or rendered", async () => {
  const { deps, spoken, jobs, uploads } = fakeDeps();
  const result = await runBuild(videoRequest({ voice: "clone-of-someone" }), deps);
  assert.equal(result.type, "failed");
  assert.equal((result.event as { code: string }).code, "INVALID_REQUEST");
  assert.ok(validators.failed(result.event), JSON.stringify(validators.failed.errors));
  assert.deepEqual([spoken, jobs, uploads], [[], [], []]);
});

test("an English lesson is refused with a Vietnamese voice rather than read in the wrong language", async () => {
  const { deps, spoken } = fakeDeps();
  const result = await runBuild(videoRequest({ language: "en", voice: "vi-vais1000" }), deps);
  assert.equal((result.event as { code: string }).code, "INVALID_REQUEST");
  assert.deepEqual(spoken, []);
});

test("no voice means the default voice", async () => {
  const { deps } = fakeDeps();
  assert.equal((await runBuild(videoRequest({ voice: null }), deps)).type, "completed");
});

test("a cancel while rendering aborts through the cancel signal and answers CANCELLED with the rendered seconds", async () => {
  let started!: () => void;
  const renderStarted = new Promise<void>((r) => (started = r));
  let aborted = false;
  const { deps, uploads, hosted, video } = fakeDeps({}, {
    renderer: {
      render: (job) => new Promise<void>((_, reject) => {
        job.cancelSignal(() => { aborted = true; reject(new Error("Rendering was cancelled")); });
        job.onProgress({ progress: 0.4, renderedFrames: 95 });
        started();
      }),
    },
  });
  const running = runBuild(videoRequest(), deps);
  await renderStarted;
  assert.equal(video.cancels.cancel("b-1"), true);
  const result = await running;
  assert.equal(aborted, true);
  assert.equal(result.type, "failed");
  assert.deepEqual(result.event, { buildId: "b-1", code: "CANCELLED", message: "cancelled by the author", renderedSeconds: 3 });
  assert.ok(validators.failed(result.event), JSON.stringify(validators.failed.errors));
  assert.deepEqual(uploads, [], "a cancelled build uploads nothing");
  assert.equal(hosted[0].stopped, true);
});

test("a cancel that arrived before the build started stops it before anything is rendered", async () => {
  const { deps, jobs, video } = fakeDeps();
  assert.equal(video.cancels.cancel("b-1"), false);
  const result = await runBuild(videoRequest(), deps);
  assert.deepEqual(result.event, { buildId: "b-1", code: "CANCELLED", message: "cancelled by the author", renderedSeconds: 0 });
  assert.deepEqual(jobs, []);
});

test("a cancel for another build leaves a running one alone", async () => {
  const { deps, video } = fakeDeps();
  video.cancels.cancel("someone-else");
  assert.equal((await runBuild(videoRequest(), deps)).type, "completed");
});

test("a speech engine that fails is RENDER_FAILED; an upload that fails is UPLOAD_FAILED", async () => {
  const broken = fakeDeps({}, { makeSynthesize: () => async () => { throw new Error("piper exited with 1"); } });
  const speech = await runBuild(videoRequest(), broken.deps);
  assert.deepEqual(speech.event, { buildId: "b-1", code: "RENDER_FAILED", message: "piper exited with 1" });

  const render = fakeDeps({}, { renderer: { render: async () => { throw new Error("composition LessonVideo not found"); } } });
  assert.deepEqual(((await runBuild(videoRequest(), render.deps)).event as { code: string }).code, "RENDER_FAILED");

  const up = fakeDeps();
  up.deps.store.putFile = async () => { throw new Error("403"); };
  const result = await runBuild(videoRequest(), up.deps);
  assert.equal((result.event as { code: string }).code, "UPLOAD_FAILED");
});

test("a scene with no narration is shown for its seconds and has no audio entry", async () => {
  const { deps, jobs } = fakeDeps();
  const request = videoRequest();
  request.scenes[1] = { ...request.scenes[1], narration: "  ", seconds: 4 };
  assert.equal((await runBuild(request, deps)).type, "completed");
  assert.deepEqual(jobs[0].inputProps.scenes.map((s) => s.durationInFrames), [150, 120]);
  assert.deepEqual(jobs[0].inputProps.audio.map((a) => a.sceneId), ["s1"]);
});

test("the audio host serves only a running build's registered files, and nothing else", async () => {
  const dir = await mkdtemp(join(tmpdir(), "audio-host-"));
  await writeFile(join(dir, "scene.wav"), "RIFFdata");
  await writeFile(join(dir, "secret.txt"), "do not serve");
  const host = new HttpAudioHost("http://127.0.0.1:0");
  const server: Server = createServer((req, res) => { if (!host.handle(req, res)) res.writeHead(404).end("other"); });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  try {
    const stop = host.register("b-1", new Map([["s 1", join(dir, "scene.wav")]]));
    assert.equal(host.urlFor("b-1", "s 1"), "http://127.0.0.1:0/audio/b-1/s%201.wav");
    const ok = await fetch(`${base}/audio/b-1/s%201.wav`);
    assert.equal(ok.status, 200);
    assert.equal(ok.headers.get("content-type"), "audio/wav");
    assert.equal(await ok.text(), "RIFFdata");
    for (const path of ["/audio/b-2/s%201.wav", "/audio/b-1/other.wav", "/audio/b-1/..%2Fsecret.txt", "/audio/b-1/s%201.wav/extra", "/audio/b-1/%E0%A4%A.wav"]) {
      assert.equal((await fetch(`${base}${path}`)).status, 404, path);
    }
    assert.equal((await fetch(`${base}/audio/b-1/s%201.wav`, { method: "POST" })).status, 405);
    assert.equal(await (await fetch(`${base}/health`)).text(), "other", "other paths are left to the server");
    stop();
    assert.equal((await fetch(`${base}/audio/b-1/s%201.wav`)).status, 404, "gone when the build ends");
  } finally {
    server.close();
  }
});

test("cancel requests that are never claimed are forgotten after ten minutes", () => {
  let now = 0;
  const registry = new CancelRegistry(() => now);
  registry.cancel("b-old");
  now = 11 * 60_000;
  const control = registry.begin("b-old");
  assert.equal(control.cancelled, false);
  control.end();
});
