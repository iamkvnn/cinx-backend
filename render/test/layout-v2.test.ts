import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import JSZip from "jszip";
import { InvalidRequest, parseRequest } from "../src/request.ts";
import { buildPptx } from "../src/slides/pptx.ts";
import { illustrationSvg, loadLayoutData, shapeSvg } from "../src/style/layout-data.ts";
import { drawsLayouts, resolveScene, resolveVariant } from "../src/style/layout-resolve.ts";
import type { Illustration, LayoutSet, LayoutVariant, LessonScene, LessonStyle } from "../src/types.ts";
import { baseRequest, contractValidators, repoRoot, requestBody, scene } from "./fixtures.ts";

const validators = contractValidators();
const dir = resolve(repoRoot, "contracts/lesson-style");
const read = <T>(file: string) => JSON.parse(readFileSync(resolve(dir, file), "utf8")) as T;
const clone = <T>(v: T): T => JSON.parse(JSON.stringify(v));
const diagram = read<LessonStyle>("examples/diagram-layout.json");
const flow = read<Illustration>("examples/illustration-flow.json");
const withSet = (set: LayoutSet | null): LessonStyle => ({ ...clone(diagram), layoutSet: set });
const refSets = readdirSync(resolve(dir, "layouts")).filter((f) => f.endsWith(".json")).map((f) => [f, read<LayoutSet>(`layouts/${f}`)] as const);
const names = (zip: JSZip, pattern: RegExp) => Object.keys(zip.files).filter((n) => pattern.test(n)).sort();
const text = (xml: string) => [...xml.matchAll(/<a:t>([^<]*)<\/a:t>/g)].map((m) => m[1]).join("|");

const refused = (over: { style?: unknown; scenes?: unknown[] }, why: string) =>
  assert.throws(() => parseRequest(requestBody(over)), (e: unknown) => e instanceof InvalidRequest, why);
const edited = (edit: (set: LayoutSet) => void): LessonStyle => {
  const style = clone(diagram);
  edit(style.layoutSet!);
  return style;
};
const rect = { col: 1, row: 1, colSpan: 1, rowSpan: 1 };

// ---------------------------------------------------------------- request

test("every reference set and the diagram example are accepted by the contract and by the worker, unchanged", () => {
  assert.ok(refSets.length >= 6);
  assert.ok(validators.style(diagram), JSON.stringify(validators.style.errors));
  assert.deepEqual(parseRequest(requestBody({ style: diagram })).style, diagram);
  for (const [file, set] of refSets) {
    const style = withSet(set);
    assert.ok(validators.style(style), `${file}: ${JSON.stringify(validators.style.errors)}`);
    assert.deepEqual(parseRequest(requestBody({ style })).style, style, file);
  }
});

test("a scene's page, illustration and label are accepted by the contract, kept, and a legacy request still passes", () => {
  const page = clone(diagram.layoutSet!.variants.bullets[0]);
  const scenes = [scene({ id: "a", page, illustration: flow, label: "Bước 1", layout: "slot-2" }), scene({ id: "b", page: null, illustration: null, label: null })];
  const request = { ...baseRequest, style: diagram, scenes };
  assert.ok(validators.requested(request), JSON.stringify(validators.requested.errors));
  const parsed = parseRequest(Buffer.from(JSON.stringify(request)));
  assert.deepEqual(parsed.scenes, scenes);
  assert.deepEqual(parseRequest(requestBody()).scenes, baseRequest.scenes);
  assert.ok(validators.requested({ ...baseRequest, style: null }));
});

test("unknown attributes of an illustration node are dropped, the known ones kept", () => {
  const art = { nodes: [["rect", { x: 1, y: 2, width: 3, height: 4, fill: "brand", onload: "x()", href: "javascript:1" }]] };
  const got = parseRequest(requestBody({ scenes: [{ ...scene(), illustration: art }] })).scenes[0].illustration!;
  assert.deepEqual(got.nodes[0], ["rect", { x: 1, y: 2, width: 3, height: 4, fill: "brand" }]);
});

test("a layout set outside its grid or over the v2 limits is INVALID_REQUEST", () => {
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].at = { col: 24, row: 1, colSpan: 2, rowSpan: 1 })) }, "past column 24");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].at = { col: 1, row: 12, colSpan: 1, rowSpan: 2 })) }, "past row 12");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].at.colSpan = 25)) }, "colSpan 25");
  const bleeding = (at: object, bleed: boolean) => edited((s) => (s.variants.bullets[0].decor = [{ shape: "circle", at: { ...rect, ...at }, fill: "soft", bleed } as never]));
  parseRequest(requestBody({ style: bleeding({ col: 19, row: 8, colSpan: 8, rowSpan: 7 }, true) }));
  refused({ style: bleeding({ col: 19, row: 8, colSpan: 8, rowSpan: 7 }, false) }, "a decor that does not bleed stays inside");
  refused({ style: bleeding({ col: 25 }, true) }, "a bleeding decor still starts inside the grid");
  refused({ style: edited((s) => (s.grid = { cols: 13 as 12, rows: 12 })) }, "grid of 13 columns");
  // a set without a grid counts on 12 by 6, so a cell past column 12 is out
  refused({ style: edited((s) => { delete s.grid; s.variants.bullets[0].regions[0].at = { col: 13, row: 1, colSpan: 1, rowSpan: 1 }; }) }, "legacy grid");
  refused({ style: edited((s) => (s.variants.bullets[0].id = "slot-3")) }, "slot id");
  refused({ style: edited((s) => (s.variants.bullets[0].id = "list")) }, "family A id");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].rotate = 20)) }, "rotate 20");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].layer = 6)) }, "layer 6");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].layer = 1.5)) }, "layer 1.5");
  refused({ style: edited((s) => (s.variants.bullets[0].regions[0].items = { flow: "grid", columns: 5 })) }, "5 columns");
  refused({ style: edited((s) => (s.variants.bullets[0].useWhen = "x".repeat(121))) }, "useWhen over 120");
  refused({ style: edited((s) => (s.variants.bullets[0].regions = Array.from({ length: 11 }, () => s.variants.bullets[0].regions[0]))) }, "11 regions");
  refused({ style: edited((s) => (s.variants.bullets[0].decor = Array.from({ length: 9 }, () => ({ shape: "rect" as const, at: rect, fill: "soft" as const })))) }, "9 decor");
  refused({ style: edited((s) => (s.variants.bullets = Array.from({ length: 7 }, (_, i) => ({ ...clone(s.variants.bullets[0]), id: `v-${i}-x` })))) }, "7 variants");
  const decor = (d: object) => edited((s) => (s.variants.bullets[0].decor = [{ shape: "rect", at: rect, fill: "soft", ...d } as never]));
  refused({ style: decor({ rotate: 46 }) }, "decor rotate 46");
  refused({ style: decor({ gradient: { to: "ink" } }) }, "gradient to ink");
  refused({ style: decor({ gradient: { to: "brand", angle: 361 } }) }, "gradient angle");
  refused({ style: decor({ shape: "polygon" }) }, "polygon without points");
  refused({ style: decor({ shape: "polygon", points: "0,0 50,50" }) }, "polygon of two points");
  refused({ style: decor({ shape: "polygon", points: "0,0 50,50 120,0" }) }, "polygon point past 100");
  refused({ style: decor({ shape: "polygon", points: "0,0 50,50 <b>" }) }, "polygon markup");
  refused({ style: decor({ shape: "path" }) }, "path without d");
  refused({ style: decor({ shape: "path", d: "M0 0 L50 50 <script>" }) }, "path with markup");
  refused({ style: decor({ shape: "path", d: "L0 0 L50 50" }) }, "path without a move");
  refused({ style: decor({ shape: "path", d: "M0 0 ".repeat(121) }) }, "path over 600");
  const ok = decor({ shape: "path", d: "M0 100 C30 60 70 60 100 100 Z", gradient: { to: "bg", angle: 90 }, rotate: -45 });
  assert.equal(parseRequest(requestBody({ style: ok })).style?.layoutSet?.variants.bullets[0].decor?.[0].rotate, -45);
});

test("a scene's page, illustration and label are judged by the same rules", () => {
  const page = clone(diagram.layoutSet!.variants.bullets[0]);
  const withPage = (edit: (p: LayoutVariant) => void) => {
    const p = clone(page);
    edit(p);
    return { scenes: [{ ...scene(), page: p }] };
  };
  refused(withPage((p) => (p.id = "slot-1")), "page id slot-1");
  refused(withPage((p) => (p.id = "split")), "page id family A");
  refused(withPage((p) => (p.regions[0].rotate = -13)), "page rotate");
  refused(withPage((p) => (p.regions[0].at = { col: 1, row: 13, colSpan: 1, rowSpan: 1 })), "page cell past row 12");
  refused({ scenes: [{ ...scene(), page: "x" }] }, "page not an object");
  // the page counts on the grid of the lesson's set: past column 12 is out on a set without a grid
  const legacy = edited((s) => delete s.grid);
  refused({ style: legacy, ...withPage((p) => (p.regions[0].at = { col: 13, row: 1, colSpan: 1, rowSpan: 1 })) }, "page on a legacy set");
  parseRequest(requestBody({ style: null, ...withPage((p) => (p.regions[0].at = { col: 24, row: 12, colSpan: 1, rowSpan: 1 })) }));

  const nodes = (n: number) => Array.from({ length: n }, () => ["circle", { cx: 50, cy: 50, r: 5, fill: "brand" }]);
  const art = (over: object) => ({ scenes: [{ ...scene(), illustration: { nodes: nodes(1), ...over } }] });
  parseRequest(requestBody(art({ nodes: nodes(80) })));
  refused(art({ nodes: nodes(81) }), "81 nodes");
  refused(art({ nodes: [] }), "no nodes");
  refused(art({ nodes: [["text", { x: 1, y: 2 }]] }), "text node");
  refused(art({ nodes: [["circle", { cx: 1, cy: 1, r: 1, fill: "#FF0000" }]] }), "colour code");
  refused(art({ nodes: [["circle", { cx: 1, cy: 1, r: 1, stroke: "red" }]] }), "colour name");
  refused(art({ nodes: [["circle", { cx: 1, cy: 1, r: -1 }]] }), "negative radius");
  refused(art({ nodes: [["path", { d: "M0 0 <x>" }]] }), "bad path d");
  refused(art({ nodes: [["path", { d: "M0 0".padEnd(801, "0") }]] }), "path over 800");
  refused(art({ nodes: [["polygon", { points: "0,0 1,1 a" }]] }), "bad points");
  refused(art({ nodes: [["line", { x1: "0" }]] }), "string coordinate");
  refused(art({ nodes: [["circle", { cx: 1, cy: 1, r: 1, strokeWidth: 7 }]] }), "stroke width 7");
  refused(art({ nodes: [["circle", { cx: 1, cy: 1, r: 1, opacity: 0.05 }]] }), "opacity 0.05");
  refused(art({ aspect: 3 }), "aspect 3");
  refused(art({ idea: "x".repeat(121) }), "idea over 120");
  refused({ scenes: [{ ...scene(), illustration: [] }] }, "illustration is a list");
  assert.equal(parseRequest(requestBody({ scenes: [{ ...scene(), label: "x".repeat(24) }] })).scenes[0].label, "x".repeat(24));
  refused({ scenes: [{ ...scene(), label: "x".repeat(25) }] }, "label 25");
  refused({ scenes: [{ ...scene(), label: 3 }] }, "label is a number");
});

// ---------------------------------------------------------------- resolution

test("slot-N is the N-th variant of its kind, wrapping; family-A names are slots 1 and 2; an id wins; unknown is slot 1", () => {
  const set = diagram.layoutSet!;
  const ids = set.variants.bullets.map((v) => v.id);
  assert.equal(ids.length, 3);
  const pick = (layout: LessonScene["layout"], kind: LessonScene["kind"] = "bullets") => resolveVariant(set, kind, layout).id;
  assert.equal(pick("slot-1"), ids[0]);
  assert.equal(pick("slot-2"), ids[1]);
  assert.equal(pick("slot-3"), ids[2]);
  assert.equal(pick("slot-4"), ids[0], "wraps in a set of three");
  assert.equal(pick("slot-6"), ids[2]);
  assert.equal(pick("slot-7"), ids[0], "past the six slots is unknown");
  assert.equal(pick("slot-0"), ids[0]);
  assert.equal(pick("slot-x"), ids[0]);
  assert.equal(pick(ids[2]), ids[2], "an id the author picked");
  for (const [name, slot] of [["split", 0], ["list", 0], ["wide", 0], ["columns", 0], ["card", 0], ["centred", 1], ["spotlight", 1], ["beside", 1], ["table", 1], ["tiles", 1]] as const) {
    const kind = (["title", "bullets", "code", "compare", "takeaway"] as const).find((k) => ({ split: "title", centred: "title", list: "bullets", spotlight: "bullets", wide: "code", beside: "code", columns: "compare", table: "compare", card: "takeaway", tiles: "takeaway" })[name] === k)!;
    assert.equal(pick(name, kind), set.variants[kind][slot].id, name);
  }
  const short: LayoutSet = clone(set);
  short.variants.bullets = [short.variants.bullets[0]];
  assert.equal(resolveVariant(short, "bullets", "slot-5").id, short.variants.bullets[0].id);
});

test("a scene resolves page, else its set's variant, else family A; a template draws neither", () => {
  const page = clone(diagram.layoutSet!.variants.title[0]);
  page.id = "own-page";
  const s = scene({ kind: "bullets", layout: "slot-2" });
  const withPage = scene({ kind: "bullets", layout: "slot-2", page });

  assert.equal(resolveScene(diagram, s)!.variant.id, diagram.layoutSet!.variants.bullets[1].id);
  assert.deepEqual(resolveScene(diagram, s)!.grid, { cols: 24, rows: 12 });
  assert.equal(resolveScene(diagram, withPage)!.variant.id, "own-page", "a page wins over the set");
  const legacy = withSet({ ...clone(diagram.layoutSet!), grid: undefined });
  assert.deepEqual(resolveScene(legacy, s)!.grid, { cols: 12, rows: 6 });
  assert.deepEqual(resolveScene(legacy, withPage)!.grid, { cols: 12, rows: 6 }, "a page counts on its lesson's set's grid");

  const none = withSet(null);
  assert.equal(resolveScene(none, s), null, "no set, no page: family A");
  assert.equal(resolveScene(none, withPage)!.variant.id, "own-page", "a page needs no set");
  assert.deepEqual(resolveScene(none, withPage)!.grid, { cols: 24, rows: 12 });
  assert.equal(resolveScene(undefined, withPage), null, "no style, no palette to draw with");
  const templated: LessonStyle = { ...clone(diagram), template: { templateId: "t", aspect: 1.7778, layouts: [], mapping: { title: 0, bullets: 0, code: 0, compare: 0, takeaway: 0 } } };
  assert.equal(resolveScene(templated, withPage), null);
  assert.ok(!drawsLayouts(templated, [withPage]));
  assert.ok(drawsLayouts(none, [withPage]));
  assert.ok(!drawsLayouts(none, [s]));
  assert.ok(drawsLayouts(diagram, [s]));
});

// ---------------------------------------------------------------- SVG

test("an illustration's SVG is built from node data in the palette's colours, never from the request's markup", () => {
  const svg = illustrationSvg(flow, diagram.palette);
  assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="0 0 100 100" preserveAspectRatio="none">/);
  assert.match(svg, /fill="#D3F3EC" stroke="#0F766E" stroke-width="1.5"/, "soft on brand, from the palette");
  assert.match(svg, /stroke-linecap="round"/);
  assert.equal((svg.match(/<(rect|path|line|circle|polyline|polygon|ellipse)\b/g) ?? []).length, flow.nodes.length);
  const hostile = illustrationSvg({ nodes: [["path", { d: 'M0 0"/><script>x</script>', fill: "brand" }], ["circle", { cx: 5, cy: 5, r: 2, fill: "#FF0000", stroke: "nope" }]] }, diagram.palette);
  assert.ok(!hostile.includes("<script"), hostile);
  assert.ok(!hostile.includes("#FF0000"), "only palette roles are paint");
  assert.match(hostile, /<circle cx="5" cy="5" r="2" fill="none" stroke="none"\/>/, "an absent or unknown paint is none");
});

test("a gradient shape's SVG runs from its fill to the other role along the angle, and a polygon or path is its own data", () => {
  const down = shapeSvg({ shape: "rect", fill: "brand", gradient: { to: "bg", angle: 180 } }, diagram.palette);
  assert.match(down, /x1="0.5" y1="0" x2="0.5" y2="1"/);
  assert.match(down, /stop-color="#0F766E"\/><stop offset="1" stop-color="#F4F8F7"/);
  assert.match(shapeSvg({ shape: "rect", fill: "brand", gradient: { to: "bg", angle: 90 } }, diagram.palette), /x1="0" y1="0.5" x2="1" y2="0.5"/);
  assert.match(shapeSvg({ shape: "polygon", fill: "accent", points: "0,0 100,0 50,100", opacity: 0.5 }, diagram.palette), /<polygon points="0,0 100,0 50,100" fill="#F59E0B" fill-opacity="0.5"\/>/);
  assert.match(shapeSvg({ shape: "path", fill: "soft", d: "M0 0 L100 100" }, diagram.palette), /<path d="M0 0 L100 100"/);
  assert.ok(!shapeSvg({ shape: "path", fill: "soft", d: '"><script>' }, diagram.palette).includes("<script"));
});

// ---------------------------------------------------------------- PPTX

const deck: LessonScene[] = [
  scene({ id: "t", kind: "title", heading: "Indexes in MySQL", lines: ["Chỉ mục"], layout: "slot-1", illustration: flow, narration: "Welcome." }),
  scene({ id: "b", kind: "bullets", heading: "How a query flows", lines: ["filter", "sort", "fetch"], layout: "dg-flow", illustration: flow, narration: "Flow." }),
  scene({ id: "p", kind: "bullets", heading: "A page of its own", lines: ["a quote worth reading", "second point", "third point"], label: "Lưu ý", page: read<LayoutSet>("layouts/bold.json").variants.bullets[0], narration: "Own page." }),
  scene({ id: "c", kind: "code", heading: "Create one", lines: ["mind the column"], code: "CREATE INDEX i ON t (c);", layout: "slot-2", narration: "Code." }),
  scene({ id: "k", kind: "takeaway", heading: "Remember", lines: ["Index what you filter on"], layout: "slot-9", narration: "Remember." }),
];
const slideXml = async (zip: JSZip) => Promise.all(names(zip, /^ppt\/slides\/slide\d+\.xml$/).map((n) => zip.file(n)!.async("string")));

test("a deck from the diagram style with an illustration scene and a page scene opens: slides, notes, SVG pictures built from data", async () => {
  const bytes = await buildPptx({ lessonTitle: "Indexes", language: "en", scenes: deck, style: diagram }, { data: await loadLayoutData() });
  const zip = await JSZip.loadAsync(bytes);
  const xml = await slideXml(zip);
  assert.equal(xml.length, deck.length);
  assert.equal(names(zip, /^ppt\/notesSlides\/notesSlide\d+\.xml$/).length, deck.length);

  const svgs = names(zip, /^ppt\/media\/.*\.svg$/);
  assert.ok(svgs.length >= 2, `an illustration on each of two scenes, got ${svgs.length}`);
  const flowSvgs = (await Promise.all(svgs.map((n) => zip.file(n)!.async("string")))).filter((s) => s.includes('stroke-width="1.5"'));
  assert.equal(flowSvgs.length, 2, "the flow drawing on the title and on the bullets scene");
  assert.ok(flowSvgs.every((s) => s.includes("#0F766E") && !s.includes("<script")));
  assert.match(xml[0], /asvg:svgBlip/);
  assert.match(text(xml[0]), /Indexes in MySQL\|Chỉ mục/);
  assert.match(text(xml[1]), /How a query flows.*filter.*sort.*fetch/);
  assert.match(text(xml[3]), /CREATE INDEX i ON t \(c\);/);
  assert.match(text(xml[4]), /Remember/);
});

test("the page scene is drawn from its page: quote and label regions, the rest of the lines in a lines region, a stack of layers", async () => {
  const bytes = await buildPptx({ lessonTitle: "Indexes", language: "en", scenes: deck, style: diagram }, { data: await loadLayoutData() });
  const page = text((await slideXml(await JSZip.loadAsync(bytes)))[2]);
  assert.match(page, /^Lưu ý\|a quote worth reading\|.*second point.*third point/s, "label, then the quote, then the other lines");
  assert.ok(!/A page of its own/.test(page), "bd-quote has no heading region");
  assert.equal((page.match(/a quote worth reading/g) ?? []).length, 1, "the first line is the quote only, not a list item too");
});

test("rotation, layers, gradients, polygons and four-column items are drawn", async () => {
  const bold = read<LayoutSet>("layouts/bold.json");
  const style = withSet(bold);
  const scenes = [
    scene({ id: "t", kind: "title", heading: "Stamped", lines: ["sub"], layout: "bd-stamp", narration: "n" }),
    scene({ id: "b", kind: "bullets", heading: "Four steps", lines: ["one", "two", "three", "four"], layout: "bd-steps", narration: "n" }),
    scene({ id: "s", kind: "title", heading: "Slash", lines: ["sub"], label: "Mới", layout: "bd-slash", narration: "n" }),
  ];
  const zip = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes, style }, { data: await loadLayoutData() }));
  const xml = await slideXml(zip);
  const turn = bold.variants.title[1].regions.concat(bold.variants.title[1].decor as never).find((r) => (r as { rotate?: number }).rotate)!.rotate!;
  assert.match(xml[0], new RegExp(`rot="${Math.round(turn * 60000)}"`), "the turned shape carries its rotation in 60000ths of a degree");
  const items = xml[1].match(/<a:t>(one|two|three|four)<\/a:t>/g) ?? [];
  assert.equal(items.length, 4);
  const xs = new Set([...xml[1].matchAll(/<p:sp>(?:(?!<\/p:sp>).)*?<a:off x="(\d+)"[^>]*\/>(?:(?!<\/p:sp>).)*?<a:t>(?:one|two|three|four)<\/a:t>/gs)].map((m) => m[1]));
  assert.equal(xs.size, 4, "four items side by side");
  assert.ok(names(zip, /^ppt\/media\/.*\.svg$/).length >= 2, "the polygon and the path are pictures");

  const glow = await JSZip.loadAsync(
    await buildPptx({ lessonTitle: "t", language: "en", scenes: [scene({ id: "g", kind: "title", heading: "Aurora", lines: ["x"], layout: "gl-aurora", narration: "n" })], style: withSet(read<LayoutSet>("layouts/glow.json")) }, { data: await loadLayoutData() }),
  );
  const svgs = await Promise.all(names(glow, /^ppt\/media\/.*\.svg$/).map((n) => glow.file(n)!.async("string")));
  assert.ok(svgs.some((s) => s.includes("<linearGradient")), "a gradient decor is an SVG picture with a gradient");
});

test("every reference set draws a deck that opens, whatever the scene", async () => {
  const scenes: LessonScene[] = [
    ...(["title", "bullets", "code", "compare", "takeaway"] as const).flatMap((kind) =>
      [1, 2, 3, 4].map((n) =>
        scene({
          id: `${kind}-${n}`, kind, heading: "Heading of the scene", lines: ["first line", "second line", "third line"], code: kind === "code" ? "SELECT 1;" : null, layout: `slot-${n}`, label: "Nhãn", illustration: n % 2 ? flow : null,
          columns: kind === "compare" ? [{ title: "A", items: ["x"] }, { title: "B", items: ["y"] }] : null, narration: "n",
        }),
      ),
    ),
  ];
  const data = await loadLayoutData();
  for (const [file, set] of refSets) {
    const zip = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes, style: withSet(set) }, { data }));
    assert.equal((await slideXml(zip)).length, scenes.length, file);
  }
});

test("without a layout set the deck is the plain one: the same bytes as before, and a page alone draws only its own scene", async () => {
  const plainScenes = deck.map((s) => ({ ...s, page: undefined, illustration: undefined, label: undefined }));
  const plain = await buildPptx({ lessonTitle: "t", language: "en", scenes: plainScenes });
  const noSet = await buildPptx({ lessonTitle: "t", language: "en", scenes: plainScenes, style: withSet(null) });
  const a = await JSZip.loadAsync(plain);
  const b = await JSZip.loadAsync(noSet);
  assert.deepEqual(names(b, /./), names(a, /./));
  for (const n of names(a, /^ppt\/slides\/slide\d+\.xml$/)) assert.equal(await b.file(n)!.async("string"), await a.file(n)!.async("string"), n);
  assert.equal(names(a, /^ppt\/media\/.*\.svg$/).length, 0);
  const unnamed = (x: string) => x.replace(/name="Slide \d+"/, "");

  const mixed = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes: [plainScenes[0], deck[2], plainScenes[3]], style: withSet(null) }, { data: await loadLayoutData() }));
  const xml = await slideXml(mixed);
  const base = await slideXml(a);
  assert.equal(unnamed(xml[0]), unnamed(base[0]), "a scene without a page is the plain slide");
  assert.equal(unnamed(xml[2]), unnamed(base[3]));
  assert.match(text(xml[1]), /a quote worth reading/);
  assert.notEqual(xml[1], base[2]);
});
