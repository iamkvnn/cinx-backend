import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import JSZip from "jszip";
import { config } from "../src/config.ts";
import { InvalidRequest, parseRequest } from "../src/request.ts";
import { buildPptx } from "../src/slides/pptx.ts";
import { runBuild } from "../src/build.ts";
import { iconSvg, loadLayoutData, type LayoutData } from "../src/style/layout-data.ts";
import { resolveVariant } from "../src/style/layout-resolve.ts";
import type { LayoutSet, LayoutVariant, LessonScene, LessonStyle } from "../src/types.ts";
import { baseRequest, contractValidators, fakeDeps, repoRoot, requestBody, scene, slidesRequest } from "./fixtures.ts";

const validators = contractValidators();
const cards = JSON.parse(readFileSync(resolve(repoRoot, "contracts/lesson-style/examples/cards-layout.json"), "utf8")) as LessonStyle;
const clone = <T>(v: T): T => JSON.parse(JSON.stringify(v));
const names = (zip: JSZip, pattern: RegExp) => Object.keys(zip.files).filter((n) => pattern.test(n)).sort();

/** Where the tests (and dev) find layout-metrics.json and the icon packs: config.lessonStyleDir, by default <checkout>/contracts/lesson-style. */
const metricsFile = resolve(config.lessonStyleDir, "layout-metrics.json");

/** A one-icon pack, so the tests do not depend on the generated Lucide file. */
const tinyData = async (): Promise<LayoutData> => ({
  ...(await loadLayoutData()),
  icons: new Map([["tiny:dot", { viewBox: 24, stroke: true, nodes: [["circle", { cx: "12", cy: "12", r: "5" }], ["path", { d: "M2 2L22 22" }]] }]]),
});

const styled = (over: Partial<LessonStyle> = {}): LessonStyle => ({ ...clone(cards), ...over });

const bad = (style: unknown) => assert.throws(() => parseRequest(requestBody({ style })), (e: unknown) => e instanceof InvalidRequest);

// ---------------------------------------------------------------- request

test("the data files are found where the config says, in dev and by RENDER_LESSON_STYLE_DIR in the image", async () => {
  assert.ok(metricsFile.endsWith("contracts/lesson-style/layout-metrics.json"));
  const data = await loadLayoutData();
  assert.equal(data.metrics.grid.cols, 12);
  assert.equal(data.metrics.grid.rows, 6);
  assert.ok(data.metrics.steps.display.size > data.metrics.steps.body.size);
});

test("a style with a layout set and icons, scenes with a variant id, icons and a column icon are accepted and kept", () => {
  assert.ok(validators.style(cards), JSON.stringify(validators.style.errors));
  const scenes = [
    scene({ id: "b", layout: "cd-grid", icons: ["lucide:database", null], lines: ["a", "b"] }),
    scene({ id: "m", kind: "compare", layout: null, lines: [], columns: [{ title: "A", items: ["x"], icon: "lucide:zap" }, { title: "B", icon: null }] }),
  ];
  const request = { ...baseRequest, style: cards, scenes };
  assert.ok(validators.requested(request), JSON.stringify(validators.requested.errors));
  const parsed = parseRequest(Buffer.from(JSON.stringify(request)));
  assert.deepEqual(parsed.style, cards);
  assert.deepEqual(parsed.scenes, scenes);
});

test("a style without a layout set, and a request from before the layout sets, still pass", () => {
  const plain = clone(cards) as Partial<LessonStyle>;
  delete plain.layoutSet;
  delete plain.icons;
  assert.deepEqual(parseRequest(requestBody({ style: plain })).style, plain);
  assert.equal(parseRequest(requestBody({ style: { ...plain, layoutSet: null } })).style?.layoutSet, null);
  assert.deepEqual(parseRequest(requestBody()).scenes, baseRequest.scenes);
});

test("a malformed layout set is INVALID_REQUEST: a cell outside the grid, a bad enum, a limit, a duplicate or family-A id", () => {
  const withVariant = (edit: (v: LayoutVariant, set: LayoutSet) => void) => {
    const style = clone(cards);
    edit(style.layoutSet!.variants.bullets[0], style.layoutSet!);
    return style;
  };
  bad(withVariant((v) => (v.regions[0].at.colSpan = 13)));
  bad(withVariant((v) => (v.regions[0].at = { col: 12, row: 1, colSpan: 2, rowSpan: 1 })));
  bad(withVariant((v) => (v.regions[0].at = { col: 1, row: 6, colSpan: 1, rowSpan: 2 })));
  bad(withVariant((v) => (v.regions[0].at.col = 0)));
  bad(withVariant((v) => (v.regions[0].at.row = 1.5)));
  bad(withVariant((v) => ((v.regions[0] as { role: string }).role = "footer")));
  bad(withVariant((v) => ((v.regions[0] as { step: string }).step = "huge")));
  bad(withVariant((v) => (v.regions[1].items!.columns = 5)));
  bad(withVariant((v) => ((v.regions[1].items as { marker: string }).marker = "star")));
  bad(withVariant((v) => ((v as { background: string }).background = "accent")));
  bad(withVariant((v) => (v.regions = [])));
  bad(withVariant((v) => (v.regions = Array.from({ length: 11 }, () => v.regions[0]))));
  bad(withVariant((v) => (v.decor = Array.from({ length: 9 }, () => ({ shape: "rect" as const, at: { col: 1, row: 1, colSpan: 1, rowSpan: 1 }, fill: "soft" as const })))));
  bad(withVariant((v) => (v.decor = [{ shape: "rect", at: { col: 1, row: 1, colSpan: 1, rowSpan: 1 }, fill: "soft", opacity: 0.01 }])));
  bad(withVariant((v) => (v.decor = [{ shape: "oval" as "rect", at: { col: 1, row: 1, colSpan: 1, rowSpan: 1 }, fill: "soft" }])));
  bad(withVariant((v) => (v.id = "list")));
  bad(withVariant((v) => (v.id = "Bad Id")));
  bad(withVariant((v, set) => (v.id = set.variants.title[0].id)));
  bad(withVariant((_v, set) => (set.variants.bullets = [])));
  bad(withVariant((_v, set) => (set.variants.bullets = Array.from({ length: 7 }, (_, i) => ({ ...clone(set.variants.bullets[0]), id: `v-${i}-x` })))));
  bad(withVariant((_v, set) => delete (set.variants as Partial<LayoutSet["variants"]>).takeaway));
  bad({ ...cards, layoutSet: "cards" });
  bad({ ...cards, icons: { enabled: "yes" } });
});

test("a scene's layout is any string up to 40 characters; its icons are ids up to 80 characters, or null", () => {
  assert.equal(parseRequest(requestBody({ scenes: [scene({ layout: "x".repeat(40) })] })).scenes[0].layout, "x".repeat(40));
  for (const over of [{ layout: "x".repeat(41) }, { layout: 3 }, { icons: "lucide:zap" }, { icons: [3] }, { icons: ["x".repeat(81)] }, { columns: [{ icon: 4 }] }]) {
    assert.throws(() => parseRequest(requestBody({ scenes: [{ ...scene(), ...over }] })), (e: unknown) => e instanceof InvalidRequest, JSON.stringify(over).slice(0, 40));
  }
});

// ---------------------------------------------------------------- resolution

test("a layout resolves: a variant id, a family-A name by position (wrapping), anything else the first", () => {
  const set = cards.layoutSet!;
  const ids = (kind: keyof LayoutSet["variants"]) => set.variants[kind].map((v) => v.id);
  const pick = (kind: LessonScene["kind"], layout: LessonScene["layout"]) => resolveVariant(set, kind, layout).id;

  assert.equal(pick("bullets", "cd-three"), ids("bullets")[2], "a variant id of its kind");
  assert.equal(pick("bullets", "list"), ids("bullets")[0], "list is position 0");
  assert.equal(pick("bullets", "spotlight"), ids("bullets")[1], "spotlight is position 1");
  assert.equal(pick("title", "centred"), ids("title")[1]);
  assert.equal(pick("takeaway", "tiles"), ids("takeaway")[1]);
  assert.equal(pick("compare", "table"), ids("compare")[1]);
  assert.equal(pick("code", "beside"), ids("code")[1]);
  assert.equal(pick("bullets", "tiles"), ids("bullets")[1], "the name's position, counted in the scene's kind");

  assert.equal(pick("bullets", undefined), ids("bullets")[0]);
  assert.equal(pick("bullets", null), ids("bullets")[0]);
  assert.equal(pick("bullets", "nope"), ids("bullets")[0]);
  assert.equal(pick("bullets", "cd-hero"), ids("bullets")[0], "an id of another kind is not an id of this one");

  const one: LayoutSet = clone(set);
  one.variants.bullets = [one.variants.bullets[0]];
  assert.equal(resolveVariant(one, "bullets", "spotlight").id, one.variants.bullets[0].id, "position 1 wraps in a set of one");
  const three: LayoutSet = clone(set);
  three.variants.title.push({ ...clone(three.variants.title[0]), id: "cd-third" });
  assert.equal(resolveVariant(three, "title", "centred").id, three.variants.title[1].id);
  assert.equal(resolveVariant(three, "title", "cd-third").id, "cd-third");
});

// ---------------------------------------------------------------- PPTX

const deck: LessonScene[] = [
  scene({ id: "t", kind: "title", heading: "Indexes in MySQL", lines: ["Chỉ mục & truy vấn"], narration: "Welcome." }),
  scene({ id: "b", kind: "bullets", heading: "Why indexes help", lines: ["keys stay sorted", "lookups are O(log n)", "writes cost a little"], icons: ["tiny:dot", null, "unknown:icon"], layout: "cd-grid", narration: "Bullets." }),
  scene({ id: "c", kind: "code", heading: "Create one", lines: ["mind the column"], code: "CREATE INDEX i ON t (c);\nSELECT 1;", narration: "Code." }),
  scene({ id: "m", kind: "compare", heading: "Hash or B-tree", columns: [{ title: "B-tree", items: ["ranges"], icon: "tiny:dot" }, { title: "Hash", items: ["equality only"] }], narration: "Compare." }),
  scene({ id: "k", kind: "takeaway", heading: "Remember", lines: ["Index what you filter on"], layout: "cd-brand", narration: "Remember." }),
];
const text = (xml: string) => [...xml.matchAll(/<a:t>([^<]*)<\/a:t>/g)].map((m) => m[1]).join("|");

test("a styled draft with a layout set opens: a slide per scene, native text, SVG icons from the pack, notes, no template needed", async () => {
  const bytes = await buildPptx({ lessonTitle: "Indexes", language: "en", scenes: deck, style: cards }, { data: await tinyData() });
  const zip = await JSZip.loadAsync(bytes);
  const slides = names(zip, /^ppt\/slides\/slide\d+\.xml$/);
  assert.equal(slides.length, deck.length);
  assert.equal(names(zip, /^ppt\/notesSlides\/notesSlide\d+\.xml$/).length, deck.length);
  const xml = await Promise.all(slides.map((n) => zip.file(n)!.async("string")));

  assert.match(text(xml[0]), /Indexes in MySQL\|Chỉ mục &amp; truy vấn/);
  assert.match(text(xml[1]), /Why indexes help/);
  assert.match(text(xml[1]), /keys stay sorted/);
  assert.match(xml[2], /typeface="Courier New"/);
  assert.match(text(xml[2]), /CREATE INDEX i ON t \(c\);/);
  assert.match(text(xml[3]), /B-tree.*ranges.*Hash.*equality only/);
  assert.match(text(xml[4]), /Remember.*1.*Index what you filter on/);
  assert.match(xml[4], /<p:bg>.*?0F766E/s, "cd-brand's page background is the palette's brand colour");
  assert.match(xml[0], /<p:bg>.*?D3F3EC/s, "cd-hero's page background is the palette's soft colour");

  const svgs = names(zip, /^ppt\/media\/.*\.svg$/);
  assert.equal(svgs.length, 2, "the bullets scene's first icon and the compare column's icon");
  const svg = await zip.file(svgs[0])!.async("string");
  assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg"/);
  assert.match(svg, /stroke="#0F766E"/, "drawn in the style's colour");
  assert.match(svg, /<circle cx="12" cy="12" r="5"\/><path d="M2 2L22 22"\/>/, "from the pack's node data");
  assert.match(xml[1], /asvg:svgBlip/);
  assert.ok(xml.slice(0, 1).every((x) => !/<p:pic>/.test(x)), "no picture where there is no icon");

  const notes = (await Promise.all(names(zip, /^ppt\/notesSlides\/notesSlide\d+\.xml$/).map((n) => zip.file(n)!.async("string")))).map(text).join("\n");
  for (const s of deck) assert.ok(notes.includes(s.narration));
});

test("an icon id that is not in a pack, icons switched off, or no pack at all draws no image, and the lines still show", async () => {
  const off = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes: deck, style: styled({ icons: { enabled: false } }) }, { data: await tinyData() }));
  assert.equal(names(off, /^ppt\/media\/.*\.svg$/).length, 0);
  const none = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes: deck, style: cards }, { data: { ...(await tinyData()), icons: new Map() } }));
  assert.equal(names(none, /^ppt\/media\/.*\.svg$/).length, 0);
  assert.match(text(await none.file("ppt/slides/slide2.xml")!.async("string")), /keys stay sorted\|.*lookups are O\(log n\)/s);
});

test("an icon's SVG is built from node data only: unknown tags and attributes in a pack are dropped, values are escaped", async () => {
  const art = { viewBox: 24, stroke: false, nodes: [["path", { d: 'M0 0"/><script>x</script>' }]] as [string, Record<string, string>][] };
  const svg = iconSvg(art, "ff0000");
  assert.ok(!svg.includes("<script"), svg);
  assert.match(svg, /fill="#ff0000"/);
  assert.match(iconSvg(art, 'red" onload="x'), /fill="#000000"/, "a colour that is not RRGGBB is never put in the markup");
});

test("the icon packs of the contracts folder load, and a pack's id is pack:name", async () => {
  const data = await loadLayoutData();
  const ids = [...data.icons.keys()];
  assert.ok(ids.every((id) => /^[a-z][a-z0-9-]+:[a-z0-9-]+$/.test(id)));
  if (ids.length) assert.ok(ids[0].startsWith("lucide:"));
});

test("a style without a layout set, or with a template, gets the plain deck: the same bytes as with no style at all", async () => {
  const plain = await buildPptx({ lessonTitle: "t", language: "en", scenes: deck });
  const same = async (style: LessonStyle) => {
    const a = await JSZip.loadAsync(plain);
    const b = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes: deck, style }));
    assert.deepEqual(names(b, /./), names(a, /./));
    for (const n of names(a, /^ppt\/slides\/slide\d+\.xml$/)) assert.equal(await b.file(n)!.async("string"), await a.file(n)!.async("string"), n);
  };
  const noSet = clone(cards);
  noSet.layoutSet = null;
  await same(noSet);
  const template = styled({ template: { templateId: "t", aspect: 1.7778, layouts: [{ index: 0, name: "x", texts: [], shapes: [] }], mapping: { title: 0, bullets: 0, code: 0, compare: 0, takeaway: 0 } } });
  await same(template);
  const slides = await JSZip.loadAsync(plain);
  assert.ok((await slides.file("ppt/slides/slide1.xml")!.async("string")).includes("EFF6FF"), "the plain title page");
});

test("a SLIDES build for a style with a layout set draws it, reads the logo from the bucket and keeps going when it cannot", async () => {
  const { deps, uploads } = fakeDeps();
  const logged: string[] = [];
  deps.log = (m) => void logged.push(m);
  const style = styled({ logo: { light: "brand/u/logo.png" } });
  const result = await runBuild(slidesRequest({ style, scenes: deck }), deps);
  assert.equal(result.type, "completed", JSON.stringify(result.event));
  assert.deepEqual(uploads.map((u) => u.key), ["ai-builds/b-1/slides.pdf", "ai-builds/b-1/slides.pptx"]);
  assert.ok(logged.some((m) => m.includes("brand/u/logo.png")), "the missing logo is logged, not fatal");
});
