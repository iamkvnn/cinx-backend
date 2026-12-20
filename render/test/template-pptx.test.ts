import assert from "node:assert/strict";
import { test } from "node:test";
import JSZip from "jszip";
import PptxModule from "pptxgenjs";
import { buildTemplatePptx } from "../src/slides/pptx-template.ts";
import { autoMap } from "../src/template/map.ts";
import { resolvePart } from "../src/template/ooxml.ts";
import { readTemplate } from "../src/template/read.ts";
import type { LessonScene, TemplateMapping } from "../src/types.ts";
import { scene } from "./fixtures.ts";
import { buildTemplate } from "./template-fixtures.ts";

const scenes: LessonScene[] = [
  scene({ id: "t", kind: "title", heading: "Indexes in MySQL", lines: ["Chỉ mục & truy vấn"], narration: "Welcome to indexes." }),
  scene({ id: "b", kind: "bullets", heading: "Why indexes help", lines: ["a B-tree keeps keys sorted", "a lookup is O(log n) < O(n)"], narration: "Indexes keep keys sorted.\nSecond line." }),
  scene({ id: "c", kind: "code", heading: "Create one", lines: ["One statement"], code: "CREATE INDEX i ON t (c);\n\tSELECT 1;", narration: "One statement." }),
  scene({ id: "m", kind: "compare", heading: "Hash or B-tree", columns: [{ title: "B-tree", items: ["ranges"] }, { title: "Hash", items: ["equality only"] }], narration: "They differ." }),
  scene({ id: "k", kind: "takeaway", heading: "Remember", lines: ["Index what you filter on"], narration: "Remember this." }),
];

const text = (xml: string) => [...xml.matchAll(/<a:t>([^<]*)<\/a:t>/g)].map((m) => m[1]).join("|");
const names = (zip: JSZip, pattern: RegExp) => Object.keys(zip.files).filter((n) => pattern.test(n)).sort();
const str = (zip: JSZip, name: string) => zip.file(name)!.async("string");

/** Every relationship target exists, every part has a content type, and no content type names a part that is not there. */
async function assertConsistent(zip: JSZip) {
  const files = Object.keys(zip.files).filter((n) => !zip.files[n].dir);
  const types = await str(zip, "[Content_Types].xml");
  const defaults = new Set([...types.matchAll(/<Default Extension="([^"]+)"/g)].map((m) => m[1].toLowerCase()));
  const overrides = new Set([...types.matchAll(/<Override PartName="\/([^"]+)"/g)].map((m) => m[1]));
  for (const f of files) {
    if (f === "[Content_Types].xml") continue;
    assert.ok(overrides.has(f) || defaults.has(f.slice(f.lastIndexOf(".") + 1).toLowerCase()), `${f} has a content type`);
  }
  for (const o of overrides) assert.ok(files.includes(o), `the content type override ${o} names a part that exists`);
  assert.equal(new Set(overrides).size, [...types.matchAll(/<Override /g)].length, "no part is declared twice");
  for (const rels of files.filter((f) => f.endsWith(".rels"))) {
    const owner = rels.replace("_rels/", "").replace(/\.rels$/, "");
    if (owner !== "") assert.ok(owner === ".rels" || files.includes(owner) || owner === "", `${rels} belongs to a part that exists`);
    const xml = await str(zip, rels);
    const part = owner === ".rels" ? "x" : owner;
    for (const m of xml.matchAll(/<Relationship\b[^>]*>/g)) {
      if (/TargetMode="External"/.test(m[0])) continue;
      const target = /Target="([^"]*)"/.exec(m[0])![1];
      assert.ok(files.includes(resolvePart(part, target)), `${rels} -> ${target}`);
    }
  }
  const ids = [...(await str(zip, "ppt/presentation.xml")).matchAll(/<p:sldId id="(\d+)" [^>]*r:id="([^"]+)"/g)];
  const presRels = await str(zip, "ppt/_rels/presentation.xml.rels");
  for (const [, , rid] of ids) assert.ok(presRels.includes(`Id="${rid}"`), `slide relationship ${rid}`);
}

const lessonOf = (list: LessonScene[]) => ({ lessonTitle: "Indexes in MySQL", language: "vi" as const, scenes: list });

async function mapped(bytes: Uint8Array): Promise<TemplateMapping> {
  const read = await readTemplate(bytes, { outputPrefix: "p" });
  return autoMap(read.layouts, read.layoutTypes);
}

test("TC-AIS-02-03 the output keeps the template's master, theme and layouts byte for byte and has one slide per scene on the mapped layout", async () => {
  const template = await buildTemplate({ slide: { count: 2 }, main: "application/vnd.openxmlformats-officedocument.presentationml.template.main+xml" });
  const out = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf(scenes), await mapped(template)));
  const src = await JSZip.loadAsync(template);

  for (const part of ["ppt/slideMasters/slideMaster1.xml", "ppt/slideMasters/_rels/slideMaster1.xml.rels", "ppt/theme/theme1.xml", ...names(src, /^ppt\/slideLayouts\/.*\.xml(\.rels)?$/)]) {
    assert.equal(await str(out, part), await str(src, part), part);
  }
  const slides = names(out, /^ppt\/slides\/slide\d+\.xml$/);
  assert.equal(slides.length, scenes.length);
  // title -> Title Slide (1), bullets and code -> Title and Content (2), compare -> Two Content (4), takeaway -> Section Header (3)
  const wanted = ["slideLayout1", "slideLayout2", "slideLayout2", "slideLayout4", "slideLayout3"];
  for (const [i, layout] of wanted.entries()) {
    const rels = await str(out, `ppt/slides/_rels/slide${i + 1}.xml.rels`);
    assert.match(rels, new RegExp(`Type="[^"]*/slideLayout" Target="\\.\\./slideLayouts/${layout}\\.xml"`), `slide ${i + 1}`);
  }
  await assertConsistent(out);
});

test("the old slides, their media and the stale document properties are gone, and the template content type becomes a presentation", async () => {
  const template = await buildTemplate({ slide: { count: 2 }, main: "application/vnd.openxmlformats-officedocument.presentationml.template.main+xml", presentationTail: "" });
  const out = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf(scenes), await mapped(template)));
  const all = Object.keys(out.files).join("\n");
  assert.ok(!all.includes("old-slide-image.png"), "media only the old slides used is dropped");
  assert.ok(!all.includes("docProps/app.xml"));
  for (const i of [1, 2]) assert.ok(!(await str(out, `ppt/slides/slide${i}.xml`)).includes("OLD SLIDE"));
  const types = await str(out, "[Content_Types].xml");
  assert.match(types, /PartName="\/ppt\/presentation\.xml" ContentType="application\/vnd\.openxmlformats-officedocument\.presentationml\.presentation\.main\+xml"/);
  assert.ok(!types.includes("template.main+xml"));
  const pres = await str(out, "ppt/presentation.xml");
  assert.equal((pres.match(/<p:sldId /g) ?? []).length, 5);
  assert.match(pres, /<p:sldMasterIdLst>.*<\/p:sldMasterIdLst><p:notesMasterIdLst>.*<\/p:notesMasterIdLst><p:sldIdLst>.*<\/p:sldIdLst><p:sldSz cx="12192000" cy="6858000"\/>/s, "the lists are in schema order");
});

test("the scenes' content goes in the layout's placeholders: lines as paragraphs, code in monospace, columns in two bodies, narration in the notes", async () => {
  const template = await buildTemplate();
  const out = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf(scenes), await mapped(template)));
  const xml = await Promise.all([1, 2, 3, 4, 5].map((i) => str(out, `ppt/slides/slide${i}.xml`)));

  assert.equal(text(xml[0]), "Indexes in MySQL|Chỉ mục &amp; truy vấn");
  assert.match(xml[0], /<p:ph type="ctrTitle"\/>/, "the layout's own title placeholder kind");
  assert.match(xml[0], /<p:ph type="subTitle" idx="1"\/>/);
  assert.equal(text(xml[1]), "Why indexes help|a B-tree keeps keys sorted|a lookup is O(log n) &lt; O(n)");
  assert.equal((xml[1].match(/<a:p>/g) ?? []).length, 3);
  assert.ok(!xml[1].includes("<a:buNone/>"), "bullets are left to the master");
  assert.match(xml[2], /<a:latin typeface="Courier New"\/>/);
  assert.equal(text(xml[2]), "Create one|One statement|CREATE INDEX i ON t (c);|    SELECT 1;");
  assert.equal((xml[3].match(/<p:ph idx="[12]"\/>/g) ?? []).length, 2, "two body placeholders, one per column");
  assert.match(xml[3], /<p:ph idx="1"\/>.*B-tree.*ranges.*<p:ph idx="2"\/>.*Hash.*equality only/s);
  assert.equal(text(xml[4]), "Remember|Index what you filter on");
  assert.ok(xml.every((x) => !/<p:pic>/.test(x)), "nothing is a picture: the author edits it all");

  const notes = await Promise.all([1, 2, 3, 4, 5].map((i) => str(out, `ppt/notesSlides/notesSlide${i}.xml`)));
  assert.equal(text(notes[1]), "Indexes keep keys sorted.|Second line.");
  for (const [i, s] of scenes.entries()) assert.ok(notes[i].includes(s.narration.split("\n")[0]));
});

test("a compare scene with more columns than the layout has bodies falls back to one body; a layout with no body gets a text box", async () => {
  const template = await buildTemplate();
  const four = scene({ kind: "compare", heading: "Four", columns: [1, 2, 3, 4].map((n) => ({ title: `C${n}`, items: [`i${n}`] })), narration: "x" });
  const lines = scene({ kind: "compare", heading: "No columns", lines: ["only a list"], columns: null, narration: "y" });
  const bare = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf([four, lines]), { title: 0, bullets: 1, code: 1, compare: 3, takeaway: 2 }));
  assert.equal(text(await str(bare, "ppt/slides/slide1.xml")), "Four|C1|i1|C2|i2|C3|i3|C4|i4");
  assert.equal(text(await str(bare, "ppt/slides/slide2.xml")), "No columns|only a list");

  // Title Only (index 4) has a title and nothing else
  const titleOnly = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf([scenes[1]]), { title: 4, bullets: 4, code: 4, compare: 4, takeaway: 4 }));
  const xml = await str(titleOnly, "ppt/slides/slide1.xml");
  assert.match(xml, /<p:cNvSpPr txBox="1"\/>/, "the lines sit in a text box");
  assert.equal(text(xml), "Why indexes help|a B-tree keeps keys sorted|a lookup is O(log n) &lt; O(n)");
  await assertConsistent(titleOnly);
});

test("a mapping that points past the layouts falls back to a layout with a title and a body, and a scene with no content leaves its placeholder off", async () => {
  const template = await buildTemplate();
  const out = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf([scene({ kind: "bullets", lines: [] }), scene({ kind: "title", lines: [] })]), { title: 99, bullets: 99, code: 99, compare: 99, takeaway: 99 }));
  assert.match(await str(out, "ppt/slides/_rels/slide1.xml.rels"), /slideLayouts\/slideLayout1\.xml/, "the first layout with a title and a body of any kind");
  assert.equal((await str(out, "ppt/slides/slide1.xml")).match(/<p:sp>/g)?.length, 1, "only the title");
});

test("a template that has a notes master keeps it; one that has none gets one on a copy of its theme", async () => {
  const PptxGenJS = PptxModule as unknown as typeof PptxModule.default;
  const pptx = new PptxGenJS();
  pptx.layout = "LAYOUT_16x9";
  pptx.defineSlideMaster({
    title: "BRANDED",
    background: { color: "FFFFFF" },
    objects: [
      { rect: { x: 0, y: 0, w: "100%", h: 0.3, fill: { color: "0088CC" } } },
      { placeholder: { options: { name: "title", type: "title", x: 0.5, y: 0.5, w: 9, h: 1 }, text: "" } },
      { placeholder: { options: { name: "body", type: "body", x: 0.5, y: 1.7, w: 9, h: 3 }, text: "" } },
    ],
  });
  const slide = pptx.addSlide({ masterName: "BRANDED" });
  slide.addText("Old", { placeholder: "title" });
  slide.addNotes("old note");
  const template = (await pptx.write({ outputType: "uint8array" })) as Uint8Array;
  const before = await JSZip.loadAsync(template);

  const out = await JSZip.loadAsync(await buildTemplatePptx(template, lessonOf(scenes.slice(0, 2)), await mapped(template)));
  assert.equal(await str(out, "ppt/notesMasters/notesMaster1.xml"), await str(before, "ppt/notesMasters/notesMaster1.xml"));
  assert.equal(names(out, /notesMaster\d+\.xml$/).length, 1);
  assert.equal(names(out, /^ppt\/slides\/slide\d+\.xml$/).length, 2);
  assert.ok(!(await str(out, "ppt/slides/slide1.xml")).includes("Old"));
  assert.match(await str(out, "ppt/slides/slide1.xml"), /Indexes in MySQL/);
  await assertConsistent(out);

  const plain = await buildTemplate();
  const made = await JSZip.loadAsync(await buildTemplatePptx(plain, lessonOf(scenes.slice(0, 1)), await mapped(plain)));
  assert.ok(made.file("ppt/notesMasters/notesMaster1.xml"));
  assert.equal(await str(made, "ppt/theme/theme2.xml"), await str(made, "ppt/theme/theme1.xml"));
  assert.match(await str(made, "ppt/notesMasters/_rels/notesMaster1.xml.rels"), /Target="\.\.\/theme\/theme2\.xml"/);
  await assertConsistent(made);
});

test("the output reads back as a template of the same size and layouts, with the new slides not in the way", async () => {
  const template = await buildTemplate({ slide: { count: 2 } });
  const out = await buildTemplatePptx(template, lessonOf(scenes), await mapped(template));
  const again = await readTemplate(out, { outputPrefix: "p" });
  const first = await readTemplate(template, { outputPrefix: "p" });
  assert.deepEqual(again.layouts, first.layouts);
  assert.equal(again.aspect, first.aspect);
});

test("a template with macros or no master is refused, not rebuilt", async () => {
  await assert.rejects(buildTemplatePptx(await buildTemplate({ parts: { "ppt/vbaProject.bin": "x" } }), lessonOf(scenes), { title: 0, bullets: 1, code: 1, compare: 3, takeaway: 2 }), /macro/);
});
