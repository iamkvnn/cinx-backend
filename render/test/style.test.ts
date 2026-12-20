import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { test } from "node:test";
import JSZip from "jszip";
import { runBuild } from "../src/build.ts";
import { InvalidRequest, parseRequest } from "../src/request.ts";
import { prepareStyleAssets, styleImageKeys } from "../src/style/assets.ts";
import { splitSentences } from "../src/tts/sentences.ts";
import type { LessonScene, LessonStyle } from "../src/types.ts";
import { HttpAssetHost } from "../src/video/audio-host.ts";
import { buildTimeline } from "../src/video/timeline.ts";
import { baseRequest, contractValidators, fakeDeps, repoRoot, requestBody, scene, slidesRequest, videoRequest } from "./fixtures.ts";
import { buildTemplate, JPEG_BYTES, PNG_BYTES } from "./template-fixtures.ts";

const validators = contractValidators();
const examples = resolve(repoRoot, "contracts/lesson-style/examples");
const example = (file: string) => JSON.parse(readFileSync(join(examples, file), "utf8")) as LessonStyle;

const withTemplate = (extra: Partial<NonNullable<LessonStyle["template"]>> = {}): LessonStyle => ({
  ...example("default.json"),
  logo: { light: "brand/u/logo-light.png", dark: "brand/u/logo-dark.png" },
  template: {
    templateId: "t-1",
    aspect: 1.7778,
    layouts: [
      { index: 0, name: "Title", background: { imageKey: "brand/u/t-1/images/image-1.png" }, texts: [{ role: "title", box: { x: 0.1, y: 0.2, w: 0.8, h: 0.3 }, font: "jakarta", size: 0.08 }], shapes: [{ type: "image", box: { x: 0, y: 0, w: 0.2, h: 0.1 }, imageKey: "brand/u/t-1/images/image-2.jpg" }, { type: "rect", box: { x: 0, y: 0.9, w: 1, h: 0.1 }, fill: "#112233" }] },
      { index: 1, name: "Content", background: { color: "#FFFFFF", imageKey: "brand/u/t-1/images/image-1.png" }, texts: [], shapes: [] },
    ],
    mapping: { title: 0, bullets: 1, code: 1, compare: 1, takeaway: 1 },
    sourceKey: "brand/u/t-1/source.pptx",
    ...extra,
  },
});

test("every example style is accepted by the contract's schema and by the worker, and comes through unchanged", () => {
  for (const file of readdirSync(examples).filter((f) => f.endsWith(".json") && f !== "illustration-flow.json")) {
    const style = example(file);
    assert.ok(validators.style(style), `${file}: ${JSON.stringify(validators.style.errors)}`);
    assert.deepEqual(parseRequest(requestBody({ style })).style, style, file);
  }
  const template = withTemplate();
  assert.ok(validators.style(template), JSON.stringify(validators.style.errors));
  assert.deepEqual(parseRequest(requestBody({ style: template })).style, template);
});

test("a request with a style, a layout, cues and steps is accepted by the contract and keeps those fields", () => {
  const scenes = [
    scene({ id: "b", layout: "spotlight", cues: [0, null], lines: ["a", "b"], narration: "One. Two." }),
    scene({ id: "c", kind: "code", lines: [], code: "SELECT 1;\nSELECT 2;", layout: "beside", cues: null, steps: [{ action: "type", line: 0, cue: 0 }, { action: "focus", line: 1, text: "SELECT", label: "the verb", cue: 1 }], narration: "Type. Focus." }),
  ];
  const request = { ...baseRequest, style: example("nocturne.json"), scenes };
  assert.ok(validators.requested(request), JSON.stringify(validators.requested.errors));
  const parsed = parseRequest(Buffer.from(JSON.stringify(request)));
  assert.deepEqual(parsed.scenes, scenes);
  assert.deepEqual(parsed.style, request.style);
  assert.equal("style" in parseRequest(requestBody()), false, "a request without a style has none");
  assert.equal(parseRequest(requestBody({ style: null })).style, null);
});

test("only known fields of the style and the scene reach the page", () => {
  const style = withTemplate() as unknown as Record<string, any>;
  style.script = "alert(1)";
  style.palette.css = "red";
  style.template.layouts[0].onload = "x";
  style.template.layouts[0].texts[0].html = "<b>";
  style.template.layouts[0].shapes[0].href = "http://evil";
  const parsed = parseRequest(requestBody({ style, scenes: [{ ...scene(), steps: [{ action: "type", line: 0, cue: 0, run: "rm -rf" }], layout: "list" }] }));
  assert.deepEqual(parsed.style, withTemplate());
  assert.deepEqual(parsed.scenes[0].steps, [{ action: "type", line: 0, cue: 0 }]);
});

test("a style or scene field that breaks the contract is INVALID_REQUEST", () => {
  const bad = (style: unknown, pattern: RegExp) => assert.throws(() => parseRequest(requestBody({ style })), (e: unknown) => e instanceof InvalidRequest && pattern.test(e.message), String(pattern));
  const ok = example("default.json");
  bad("nope", /style is not an object/);
  bad({ ...ok, version: 2 }, /version/);
  bad({ ...ok, font: "comic-sans" }, /style\.font/);
  bad({ ...ok, corner: 2 }, /corner/);
  bad({ ...ok, backdrop: "stars" }, /backdrop/);
  bad({ ...ok, palette: { ...ok.palette, ink: "red" } }, /palette\.ink/);
  bad({ ...ok, palette: { ...ok.palette, ink: undefined } }, /palette\.ink/);
  bad({ ...ok, layouts: { ...ok.layouts, title: "wide" } }, /layouts\.title/);
  bad({ ...ok, name: "" }, /name is empty/);
  bad({ ...ok, logo: { light: 7 } }, /logo\.light/);
  bad({ ...withTemplate(), template: { ...withTemplate().template, mapping: { title: -1 } } }, /mapping\.title/);
  bad({ ...withTemplate(), template: { ...withTemplate().template, layouts: [] } }, /layouts/);
  bad({ ...withTemplate(), template: { ...withTemplate().template, aspect: 5 } }, /aspect/);
  const scenes = (over: Record<string, unknown>) => requestBody({ scenes: [{ ...scene(), ...over }] });
  const badScene = (over: Record<string, unknown>, pattern: RegExp) => assert.throws(() => parseRequest(scenes(over)), (e: unknown) => e instanceof InvalidRequest && pattern.test(e.message), String(pattern));
  badScene({ layout: "x".repeat(41) }, /layout/);
  badScene({ cues: "0" }, /cues/);
  badScene({ cues: [-1] }, /cues/);
  badScene({ cues: [1.5] }, /cues/);
  badScene({ steps: Array.from({ length: 25 }, () => ({ action: "type", line: 0, cue: 0 })) }, /at most 24/);
  badScene({ steps: [{ action: "run", line: 0, cue: 0 }] }, /action/);
  badScene({ steps: [{ action: "focus", line: 0, cue: 0, text: "x".repeat(121) }] }, /text/);
  badScene({ steps: [{ action: "focus", line: 0, cue: 0, label: "x".repeat(41) }] }, /label/);
  badScene({ steps: [{ action: "type", line: -1, cue: 0 }] }, /line/);
});

test("splitSentences still gives exactly the splits the shared fixture fixes", () => {
  const { cases } = JSON.parse(readFileSync(resolve(repoRoot, "contracts/lesson-style/sentences.fixture.json"), "utf8")) as { cases: { language: string; text: string; sentences: string[] }[] };
  assert.ok(cases.length >= 8);
  for (const c of cases) assert.deepEqual(splitSentences(c.text, c.language), c.sentences, c.text);
});

test("the timeline gives each sentence's start frame from the scene's own start, from the measured audio and the gaps", () => {
  const timeline = buildTimeline([
    { id: "a", sentences: [{ text: "x", seconds: 2.5 }, { text: "y", seconds: 1.7 }, { text: "z", seconds: 0.4 }], audioSeconds: 5.0 },
    { id: "b", sentences: [{ text: "x", seconds: 1 }], audioSeconds: 1 },
    { id: "c", sentences: [], audioSeconds: 0 },
  ]);
  // sentence 2 starts after 2.5 + 0.2 = 2.7 s (81 frames), sentence 3 after 2.7 + 1.7 + 0.2 = 4.6 s (138)
  assert.deepEqual(timeline.scenes.map((s) => s.sentenceFrames), [[0, 81, 138], [0], []]);
});

test("the asset host serves a running build's registered images by key, with their type, and nothing else", async () => {
  const dir = await mkdtemp(join(tmpdir(), "asset-host-"));
  await writeFile(join(dir, "logo.png"), PNG_BYTES);
  await writeFile(join(dir, "secret.txt"), "do not serve");
  await writeFile(join(dir, "scene.wav"), "RIFFdata");
  const host = new HttpAssetHost("http://127.0.0.1:0");
  const server: Server = createServer((req, res) => { if (!host.handle(req, res)) res.writeHead(404).end("other"); });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  try {
    const stop = host.registerAssets("b-1", new Map([["a0.png", { path: join(dir, "logo.png"), contentType: "image/png" }]]));
    const stopAudio = host.register("b-1", new Map([["s1", join(dir, "scene.wav")]]));
    assert.equal(host.assetUrl("b-1", "a0.png"), "http://127.0.0.1:0/asset/b-1/a0.png");
    const ok = await fetch(`${base}/asset/b-1/a0.png`);
    assert.equal(ok.status, 200);
    assert.equal(ok.headers.get("content-type"), "image/png");
    assert.equal(ok.headers.get("access-control-allow-origin"), "*", "the video's Chrome loads it from another origin");
    assert.deepEqual(Buffer.from(await ok.arrayBuffer()), PNG_BYTES);
    for (const path of ["/asset/b-2/a0.png", "/asset/b-1/a1.png", "/asset/b-1/..%2Fsecret.txt", "/asset/b-1/a0.png/extra", "/asset/b-1/%E0%A4%A", `/asset/${encodeURIComponent(join(dir, "logo.png"))}`, "/asset/b-1/s1"]) {
      assert.equal((await fetch(`${base}${path}`)).status, 404, path);
    }
    assert.equal((await fetch(`${base}/audio/b-1/s1.wav`)).status, 200, "the narration is served as before");
    assert.equal((await fetch(`${base}/audio/b-1/a0.png`)).status, 404, "audio and images do not share keys");
    assert.equal((await fetch(`${base}/asset/b-1/a0.png`, { method: "POST" })).status, 405);
    stop();
    stopAudio();
    assert.equal((await fetch(`${base}/asset/b-1/a0.png`)).status, 404, "gone when the build ends");
  } finally {
    server.close();
    await rm(dir, { recursive: true, force: true });
  }
});

test("a style's images are downloaded, served by the worker, and replaced by their URLs; what cannot be read is left out", async () => {
  const { deps, assetsHosted } = fakeDeps();
  const files: Record<string, Uint8Array> = {
    "brand/u/logo-light.png": PNG_BYTES,
    "brand/u/logo-dark.png": Buffer.from("<svg onload=alert(1)>"),
    "brand/u/t-1/images/image-1.png": PNG_BYTES,
    "brand/u/t-1/images/image-2.jpg": JPEG_BYTES,
  };
  deps.store.get = async (key) => { if (!files[key]) throw new Error(`no ${key}`); return files[key]; };
  const logs: string[] = [];
  const workDir = await deps.video.makeWorkDir();
  const style = withTemplate();
  assert.deepEqual(styleImageKeys(style).sort(), Object.keys(files).sort());
  const page = await prepareStyleAssets(style, { store: deps.store, host: deps.video.audioHost, buildId: "b-1", workDir, log: (m) => logs.push(m) });
  assert.deepEqual(page.style.logo, { light: "http://worker/asset/b-1/a0.png" }, "the SVG is not a PNG or JPEG: left out");
  assert.equal(page.style.template!.layouts[0].background!.imageKey, "http://worker/asset/b-1/a1.png");
  assert.equal(page.style.template!.layouts[1].background!.imageKey, "http://worker/asset/b-1/a1.png", "one image, one URL");
  assert.deepEqual(page.style.template!.layouts[0].shapes.map((s) => s.imageKey), ["http://worker/asset/b-1/a2.jpg", undefined]);
  assert.equal("sourceKey" in page.style.template!, false, "the page does not get the template file's key");
  assert.deepEqual(assetsHosted.map((h) => [h.buildId, h.names]), [["b-1", ["a0.png", "a1.png", "a2.jpg"]]]);
  assert.equal(logs.length, 1);
  assert.match(logs[0], /logo-dark\.png left out/);
  assert.ok(styleImageKeys(page.style).every((k) => k.startsWith("http://worker/asset/")), "no bucket key is left in the page's style");
  page.stop();
  assert.equal(assetsHosted[0].stopped, true);
  await rm(workDir, { recursive: true, force: true });

  const gone = fakeDeps();
  gone.deps.store.get = async () => { throw new Error("404"); };
  const bare = await prepareStyleAssets(style, { store: gone.deps.store, host: gone.deps.video.audioHost, buildId: "b-2", workDir: tmpdir(), log: () => {} });
  assert.equal(bare.style.logo, null);
  assert.deepEqual(bare.style.template!.layouts[0].background, null, "a picture background with no colour falls back to none");
  assert.deepEqual(bare.style.template!.layouts[1].background, { color: "#FFFFFF" });
  assert.deepEqual(bare.style.template!.layouts[0].shapes.map((s) => s.type), ["rect"], "an image shape without its image is dropped");
  assert.deepEqual(gone.assetsHosted, [], "nothing to serve");
});

test("a styled VIDEO build gives the composition the style (images as worker URLs), each scene's layout, cues and steps, and its sentence frames", async () => {
  const { deps, jobs, assetsHosted } = fakeDeps();
  deps.store.get = async (key) => (key.endsWith(".jpg") ? JPEG_BYTES : PNG_BYTES);
  const scenes = [
    scene({ id: "s1", narration: "Indexes keep keys sorted. A lookup is fast.", layout: "spotlight", cues: [0, 1] }),
    scene({ id: "s2", kind: "code", lines: [], code: "CREATE INDEX i ON t (c);", narration: "Create one with a single statement.", steps: [{ action: "type", line: 0, cue: 0 }] }),
  ];
  const result = await runBuild(videoRequest({ scenes, style: withTemplate() }), deps);
  assert.equal(result.type, "completed");
  const [job] = jobs;
  assert.equal(job.inputProps.style!.logo!.light, "http://worker/asset/b-1/a0.png");
  assert.equal("sourceKey" in job.inputProps.style!.template!, false);
  assert.deepEqual(job.inputProps.scenes.map((s) => [s.layout, s.cues, s.steps, s.sentenceFrames]), [["spotlight", [0, 1], undefined, [0, 81]], [undefined, undefined, [{ action: "type", line: 0, cue: 0 }], [0]]]);
  assert.deepEqual(job.inputProps.scenes.map((s) => s.durationInFrames), [150, 123]);
  assert.deepEqual(assetsHosted.map((h) => [h.buildId, h.stopped]), [["b-1", true]], "images are served only while the build runs");
  assert.ok(validators.completed(result.event));
});

test("a VIDEO build with no style has no style in its props, and each scene still has its sentence frames", async () => {
  const { deps, jobs, assetsHosted } = fakeDeps();
  await runBuild(videoRequest(), deps);
  assert.equal("style" in jobs[0].inputProps, false);
  assert.deepEqual(jobs[0].inputProps.scenes.map((s) => s.sentenceFrames), [[0, 81], [0]]);
  assert.deepEqual(assetsHosted, []);
});

test("the reading PDF and the slides PDF print with the style's page copy; without a style the payload is as before", async () => {
  for (const kind of ["READING_PDF", "SLIDES"] as const) {
    const { deps, rendered, assetsHosted } = fakeDeps();
    deps.store.get = async () => PNG_BYTES;
    const request = kind === "SLIDES" ? slidesRequest({ style: withTemplate({ sourceKey: undefined }) }) : { ...baseRequest, style: withTemplate() };
    const scenes = [scene({ layout: "list", cues: [0, null] })];
    const result = await runBuild({ ...request, scenes }, deps);
    assert.equal(result.type, "completed", kind);
    const payload = rendered[0] as { style: LessonStyle; scenes: LessonScene[]; mode?: string };
    assert.equal(payload.style.logo!.light, "http://worker/asset/b-1/a0.png", kind);
    assert.deepEqual(payload.scenes[0].cues, [0, null]);
    assert.equal(payload.mode, kind === "SLIDES" ? "slides" : undefined);
    assert.equal(assetsHosted[0].stopped, true, "stopped after the print");
  }
  const plain = fakeDeps();
  await runBuild(baseRequest, plain.deps);
  assert.equal("style" in (plain.rendered[0] as object), false);
});

test("a SLIDES build whose style has a template builds the PPTX on that template's master and uploads it", async () => {
  const template = await buildTemplate({ slide: { count: 1 } });
  const { deps, uploads } = fakeDeps();
  const puts = new Map<string, Uint8Array>();
  deps.store.get = async (key) => { if (key === "brand/u/t-1/source.pptx") return template; return PNG_BYTES; };
  deps.store.put = async (key, body, contentType) => { puts.set(key, body); uploads.push({ key, bytes: body.byteLength, contentType }); };
  const style = withTemplate();
  style.template!.layouts = style.template!.layouts.slice(0, 1);
  style.template!.mapping = { title: 0, bullets: 1, code: 1, compare: 3, takeaway: 2 };
  const scenes = [scene({ id: "a", kind: "title", lines: ["sub"] }), scene({ id: "b", kind: "bullets" })];
  const result = await runBuild(slidesRequest({ style, scenes }), deps);
  assert.equal(result.type, "completed");
  const zip = await JSZip.loadAsync(puts.get("ai-builds/b-1/slides.pptx")!);
  assert.ok(zip.file("ppt/slideMasters/slideMaster1.xml"));
  assert.equal(Object.keys(zip.files).filter((n) => /^ppt\/slides\/slide\d+\.xml$/.test(n)).length, 2);
  assert.match(await zip.file("ppt/slides/_rels/slide2.xml.rels")!.async("string"), /slideLayout2\.xml/);
  assert.equal(Object.keys(zip.files).some((n) => n.includes("old-slide-image")), false);
  assert.ok(validators.completed(result.event));
});

test("when the template file can no longer be read the PPTX is made on the plain layout and the build still completes", async () => {
  const { deps, uploads } = fakeDeps();
  const logs: string[] = [];
  deps.log = (m) => logs.push(m);
  deps.store.get = async (key) => { if (key.endsWith("source.pptx")) throw new Error("NoSuchKey"); return PNG_BYTES; };
  const result = await runBuild(slidesRequest({ style: withTemplate(), scenes: [scene()] }), deps);
  assert.equal(result.type, "completed");
  assert.deepEqual(uploads.map((u) => u.key), ["ai-builds/b-1/slides.pdf", "ai-builds/b-1/slides.pptx"]);
  assert.ok(logs.some((l) => /cannot be read, the PPTX uses the plain layout/.test(l)));
});

test("a template that is no longer a valid package fails the build as RENDER_FAILED with the reason", async () => {
  const { deps } = fakeDeps();
  deps.store.get = async (key) => (key.endsWith("source.pptx") ? Buffer.from("PK\u0003\u0004 definitely not a zip of any kind, but long enough") : PNG_BYTES);
  const result = await runBuild(slidesRequest({ style: withTemplate(), scenes: [scene()] }), deps);
  assert.equal(result.type, "failed");
  assert.equal((result.event as { code: string }).code, "RENDER_FAILED");
  assert.match((result.event as { message: string }).message, /zip/);
});

test("the style given to a build is not changed by serving its images", async () => {
  const { deps } = fakeDeps();
  deps.store.get = async () => PNG_BYTES;
  const style = withTemplate();
  const before = JSON.stringify(style);
  await runBuild(slidesRequest({ style: { ...style, template: { ...style.template!, sourceKey: undefined } }, scenes: [scene()] }), deps);
  assert.equal(JSON.stringify(style), before);
});

test("TC-AIS-07-05 a course's layout set reaches the VIDEO props and the slides and reading PDF payloads unchanged, so the three draw one set", async () => {
  const style = example("sheet-art.json");
  const scenes = [scene({ id: "s1", kind: "title", layout: "sh-cell", narration: "One." }), scene({ id: "s2", kind: "bullets", layout: "sh-tiles", lines: ["a"], narration: "Two." })];
  const video = fakeDeps();
  assert.equal((await runBuild(videoRequest({ scenes, style }), video.deps)).type, "completed");
  assert.deepEqual(video.jobs[0].inputProps.style!.layoutSet, style.layoutSet, "video");
  for (const kind of ["READING_PDF", "SLIDES"] as const) {
    const { deps, rendered } = fakeDeps();
    const request = kind === "SLIDES" ? slidesRequest({ style, scenes }) : { ...baseRequest, style, scenes };
    assert.equal((await runBuild(request, deps)).type, "completed", kind);
    assert.deepEqual((rendered[0] as { style: LessonStyle }).style.layoutSet, style.layoutSet, kind);
  }
});
