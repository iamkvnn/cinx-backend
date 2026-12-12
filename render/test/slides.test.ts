import assert from "node:assert/strict";
import { test } from "node:test";
import JSZip from "jszip";
import { runBuild } from "../src/build.ts";
import { buildPptx, PPTX_CONTENT_TYPE } from "../src/slides/pptx.ts";
import type { LessonScene } from "../src/types.ts";
import { baseRequest, contractValidators, fakeDeps, scene, slidesRequest } from "./fixtures.ts";

const validators = contractValidators();

const scenes: LessonScene[] = [
  scene({ id: "t", kind: "title", heading: "Indexes in MySQL", lines: ["Chỉ mục & truy vấn"], narration: "Welcome to indexes." }),
  scene({ id: "b", kind: "bullets", heading: "Why indexes help", lines: ["a B-tree keeps keys sorted", "a lookup is O(log n)"], narration: "Indexes keep keys sorted." }),
  scene({ id: "c", kind: "code", heading: "Create one", lines: [], code: "CREATE INDEX i ON t (c);\nSELECT 1;", narration: "One statement." }),
  scene({ id: "m", kind: "compare", heading: "Hash or B-tree", columns: [{ title: "B-tree", items: ["ranges"] }, { title: "Hash", items: ["equality only"] }], narration: "They differ." }),
  scene({ id: "k", kind: "takeaway", heading: "Remember", lines: ["Index what you filter on"], narration: "Remember this." }),
];

const text = (xml: string) => [...xml.matchAll(/<a:t>([^<]*)<\/a:t>/g)].map((m) => m[1]).join("|");
const names = (zip: JSZip, pattern: RegExp) => Object.keys(zip.files).filter((n) => pattern.test(n)).sort();

test("the PPTX has one 16:9 slide per scene, real text, a monospace code box, two columns and the narration in the notes", async () => {
  const bytes = await buildPptx({ lessonTitle: "Indexes in MySQL", language: "vi", scenes });
  const zip = await JSZip.loadAsync(bytes);
  const slides = names(zip, /^ppt\/slides\/slide\d+\.xml$/);
  assert.equal(slides.length, scenes.length);
  assert.equal(names(zip, /^ppt\/notesSlides\/notesSlide\d+\.xml$/).length, scenes.length);

  const presentation = await zip.file("ppt/presentation.xml")!.async("string");
  assert.match(presentation, /<p:sldSz cx="9144000" cy="5143500"/, "16:9");

  const xml = await Promise.all(slides.map((n) => zip.file(n)!.async("string")));
  assert.match(text(xml[0]), /Indexes in MySQL\|Chỉ mục &amp; truy vấn/);
  assert.match(text(xml[1]), /Why indexes help\|a B-tree keeps keys sorted\|a lookup is O\(log n\)/);
  assert.match(xml[1], /<a:buChar/, "bullets are real bullets");
  assert.match(xml[2], /typeface="Courier New"/);
  assert.match(text(xml[2]), /CREATE INDEX i ON t \(c\);/);
  assert.match(text(xml[3]), /B-tree.*ranges.*Hash.*equality only/);
  assert.ok((xml[3].match(/<p:sp>/g) ?? []).length >= 5, "heading, two column titles and two bodies are separate text boxes");
  assert.match(text(xml[4]), /Remember\|Index what you filter on/);
  assert.ok(xml.every((x) => !/<p:pic>/.test(x)), "no pictures: the text stays editable");

  const notes = await Promise.all(names(zip, /^ppt\/notesSlides\/notesSlide\d+\.xml$/).map((n) => zip.file(n)!.async("string")));
  const allNotes = notes.map(text).join("\n");
  for (const s of scenes) assert.ok(allNotes.includes(s.narration), `notes carry "${s.narration}"`);
});

test("a compare scene without columns falls back to its lines, and an empty code scene does not throw", async () => {
  const bytes = await buildPptx({ lessonTitle: "t", language: "en", scenes: [scene({ kind: "compare", lines: ["only a list"], columns: null }), scene({ kind: "code", code: null })] });
  const zip = await JSZip.loadAsync(bytes);
  assert.equal(names(zip, /^ppt\/slides\/slide\d+\.xml$/).length, 2);
});

test("a SLIDES build prints the PDF in slides mode, makes the PPTX, uploads both and completes with their files", async () => {
  const { deps, rendered, uploads } = fakeDeps();
  const request = slidesRequest({ scenes });
  const result = await runBuild(request, deps);
  assert.deepEqual(rendered, [{ lessonTitle: "Indexes in MySQL", language: "en", scenes, mode: "slides" }]);
  assert.equal(result.type, "completed");
  assert.deepEqual(uploads.map((u) => [u.key, u.contentType]), [["ai-builds/b-1/slides.pdf", "application/pdf"], ["ai-builds/b-1/slides.pptx", PPTX_CONTENT_TYPE]]);
  const event = result.event as { files: { role: string; bytes: number }[]; pages?: number };
  assert.deepEqual(event.files.map((f) => f.role), ["pdf", "pptx"]);
  assert.equal(event.files[1].bytes, uploads[1].bytes);
  assert.ok(uploads[1].bytes > 5000, "a real zip, not an empty file");
  assert.equal(event.pages, 3);
  assert.ok(validators.completed(result.event), JSON.stringify(validators.completed.errors));
});

test("the reading PDF is still printed without a mode", async () => {
  const { deps, rendered } = fakeDeps();
  await runBuild(baseRequest, deps);
  assert.equal("mode" in (rendered[0] as object), false);
});

test("a slides page that fails is RENDER_FAILED and nothing is uploaded; a failed upload is UPLOAD_FAILED", async () => {
  const bad = fakeDeps({ renderer: { render: async () => { throw new Error("not ready"); } } });
  const failed = await runBuild(slidesRequest(), bad.deps);
  assert.deepEqual(failed.event, { buildId: "b-1", code: "RENDER_FAILED", message: "not ready" });
  assert.deepEqual(bad.uploads, []);

  const up = fakeDeps();
  up.deps.store.put = async () => { throw new Error("403"); };
  assert.equal((await runBuild(slidesRequest(), up.deps) as { event: { code: string } }).event.code, "UPLOAD_FAILED");
});
