import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";
import JSZip from "jszip";
import { InvalidRequest, parseRequest } from "../src/request.ts";
import { buildPptx } from "../src/slides/pptx.ts";
import { loadLayoutData, patternSvg } from "../src/style/layout-data.ts";
import type { LayoutDecor, LayoutVariant, LessonScene, LessonStyle, SceneKind } from "../src/types.ts";
import { contractValidators, repoRoot, requestBody, scene } from "./fixtures.ts";

const dir = resolve(repoRoot, "contracts/lesson-style");
const clone = <T>(v: T): T => JSON.parse(JSON.stringify(v));
const art = JSON.parse(readFileSync(resolve(dir, "examples/sheet-art.json"), "utf8")) as LessonStyle;
const validators = contractValidators();
const EMU = 914400;

const refused = (style: unknown, why: string) => assert.throws(() => parseRequest(requestBody({ style })), (e: unknown) => e instanceof InvalidRequest, why);
const variantOf = (style: LessonStyle, kind: SceneKind, id: string): LayoutVariant => style.layoutSet!.variants[kind].find((v) => v.id === id)!;
const sceneOf = (kind: SceneKind, layout: string, over: Partial<LessonScene> = {}) => scene({ id: layout, kind, heading: "Hello world", lines: ["first", "second"], layout, narration: "n", ...over });
/** `frame: false` is a render with no components.json: no page frame, so a test of something else sees only that. */
const slides = async (scenes: LessonScene[], style: LessonStyle, frame = true) => {
  const data = await loadLayoutData();
  const zip = await JSZip.loadAsync(await buildPptx({ lessonTitle: "t", language: "en", scenes, style }, { data: frame ? data : { ...data, components: null } }));
  const xml = await Promise.all(Object.keys(zip.files).filter((n) => /^ppt\/slides\/slide\d+\.xml$/.test(n)).sort((a, b) => Number(a.match(/\d+/)![0]) - Number(b.match(/\d+/)![0])).map((n) => zip.file(n)!.async("string")));
  const svgs = await Promise.all(Object.keys(zip.files).filter((n) => /^ppt\/media\/.*\.svg$/.test(n)).sort().map((n) => zip.file(n)!.async("string")));
  return { xml, svgs, zip };
};
const accent = art.palette.accent.replace("#", "").toUpperCase();

// ---------------------------------------------------------------- request

test("the sheet-art example is accepted by the contract and by the worker, unchanged, art direction and motif included", () => {
  assert.ok(validators.style(art), JSON.stringify(validators.style.errors));
  const parsed = parseRequest(requestBody({ style: art })).style!;
  assert.deepEqual(parsed, art);
  assert.ok(parsed.artDirection?.motif?.nodes.length);
});

test("an art direction keeps its known fields only, and is judged by the schema's limits", () => {
  const style = clone(art);
  (style.artDirection as unknown as Record<string, unknown>).onload = "x()";
  (style.artDirection!.motif as unknown as Record<string, unknown>).href = "javascript:1";
  const got = parseRequest(requestBody({ style })).style!.artDirection!;
  assert.deepEqual(got, art.artDirection, "unknown fields do not reach the page");
  assert.equal(parseRequest(requestBody({ style: { ...clone(art), artDirection: null } })).style!.artDirection, null);
  for (const bad of [{ concept: "" }, { concept: "x".repeat(161) }, { concept: "ok", avoid: ["a", "b", "c", "d"] }, { concept: "ok", motif: { nodes: [] } }, "text"]) {
    refused({ ...clone(art), artDirection: bad }, JSON.stringify(bad));
  }
});

test("a glyph, a motif, a pattern and an emphasis are judged by the schema's rules", () => {
  const edit = (change: (decors: LayoutDecor[], style: LessonStyle) => void) => {
    const style = clone(art);
    change(variantOf(style, "title", "sh-cell").decor!, style);
    return style;
  };
  const glyph = (extra: Partial<LayoutDecor>): LayoutDecor => ({ shape: "glyph", at: { col: 1, row: 1, colSpan: 4, rowSpan: 3 }, fill: "line", glyph: { source: "literal", text: "A1" }, ...extra });
  assert.ok(parseRequest(requestBody({ style: edit((d) => d.push(glyph({ glyph: { source: "headingWord" } }))) })).style);
  refused(edit((d) => d.push(glyph({ glyph: undefined }))), "a glyph without its glyph");
  refused(edit((d) => d.push(glyph({ glyph: { source: "literal", text: "ABCD" } }))), "more than three characters");
  refused(edit((d) => d.push(glyph({ glyph: { source: "literal" } }))), "a literal without text");
  refused(edit((d) => d.push(glyph({ glyph: { source: "bogus" as never } }))), "unknown source");
  refused(edit((d) => d.push(glyph({ fill: undefined }))), "a glyph takes a fill");
  refused(edit((d) => d.push({ shape: "circle", at: { col: 1, row: 1, colSpan: 2, rowSpan: 2 }, fill: "line", pattern: { kind: "dots" } })), "a pattern on a circle");
  refused(edit((d) => d.push({ shape: "rect", at: { col: 1, row: 1, colSpan: 2, rowSpan: 2 }, fill: "line", pattern: { kind: "waves" as never } })), "unknown pattern");
  refused(edit((d) => d.push({ shape: "rect", at: { col: 1, row: 1, colSpan: 2, rowSpan: 2 }, fill: "line", pattern: { kind: "dots", scale: 5 } })), "scale 5");
  refused(edit((d) => d.push({ shape: "rect", at: { col: 1, row: 1, colSpan: 2, rowSpan: 2 }, pattern: { kind: "dots" } })), "a rect takes a fill");
  assert.ok(parseRequest(requestBody({ style: edit((d) => d.push({ shape: "motif", at: { col: 1, row: 1, colSpan: 2, rowSpan: 2 }, fill: "brand" })) })).style, "a motif may carry a fill, which is ignored");
  refused(edit((_, s) => { variantOf(s, "title", "sh-cell").regions[0].emphasis = "glow" as never; }), "unknown emphasis");
});

// ---------------------------------------------------------------- pattern SVG

test("a pattern's SVG draws the kind in the fill role at the shape's opacity, spaced by the metrics and the scale", async () => {
  const { metrics } = await loadLayoutData();
  const size = { w: 1.5, h: 0.5 };
  const of = (kind: "grid" | "dots" | "stripes" | "diagonal", scale?: number, extra: Partial<LayoutDecor> = {}) =>
    patternSvg({ fill: "brand", opacity: 0.35, pattern: { kind, ...(scale ? { scale } : {}) }, ...extra }, art.palette, size, metrics.pattern);
  const lines = (svg: string) => (svg.match(/ d="([^"]*)"/)![1].match(/M/g) ?? []).length;
  const spacing = metrics.pattern.spacing * metrics.pattern.defaultScale * 1000;
  assert.match(of("grid"), /viewBox="0 0 1500 500"/);
  assert.match(of("grid"), new RegExp(`stroke="${art.palette.brand}" stroke-width="${metrics.pattern.stroke * 1000}"`));
  assert.match(of("grid"), /opacity="0.35"/);
  assert.equal(lines(of("stripes")), Math.floor(500 / spacing) + 1, "horizontal lines at the spacing");
  assert.equal(lines(of("grid")), Math.floor(500 / spacing) + 1 + Math.floor(1500 / spacing) + 1, "plus the vertical lines");
  assert.ok(lines(of("stripes", 4)) < lines(of("stripes", 1)) / 3, "a coarser scale has fewer lines");
  assert.equal(lines(of("stripes")), lines(of("stripes", metrics.pattern.defaultScale)), "scale 2 when absent");
  assert.match(of("dots"), new RegExp(`stroke-linecap="round" stroke-dasharray="0 ${spacing}"`), "dots are round-capped zero-length dashes");
  assert.match(of("dots"), new RegExp(`stroke-width="${metrics.pattern.dot * 1000}"`));
  assert.match(of("diagonal"), /L/, "diagonal lines are slanted segments");
  assert.ok(!/<clipPath/.test(of("grid")));
  const poly = of("grid", 2, { points: "0,0 100,0 50,100" });
  assert.match(poly, /<clipPath id="c"><polygon points="0,0 1500,0 750,500"\/>/, "a polygon is clipped to its points, stretched over the box");
  assert.match(of("grid", 2, {}), /<svg[^>]*>/);
  assert.ok(!/<script|onload/.test(of("grid")));
});

// ---------------------------------------------------------------- PPTX

test("a sceneNumber glyph is a text box: two digits of the scene's place in the lesson, the style's font, bold, in the role at its opacity", async () => {
  const { metrics } = await loadLayoutData();
  const scenes = [sceneOf("title", "sh-cell"), sceneOf("bullets", "slot-1"), sceneOf("bullets", "sh-rows")];
  const { xml } = await slides(scenes, art);
  const third = xml[2];
  const box = third.match(/<p:sp>(?:(?!<\/p:sp>).)*?<a:t>03<\/a:t>(?:(?!<\/p:sp>).)*<\/p:sp>/s)![0].match(/^(?:(?!<\/p:sp>).)*<a:t>03/s)![0];
  assert.match(box, /<a:srgbClr val="D5DED8"><a:alpha val="60000"\/><\/a:srgbClr>/, "line role at opacity 0.6");
  assert.match(box, /typeface="Plus Jakarta Sans"/);
  assert.match(box, / b="1"/);
  assert.match(box, /algn="ctr"/);
  assert.match(box, /anchor="ctr"/);
  assert.match(box, /wrap="none"/);
  const decor = variantOf(art, "bullets", "sh-rows").decor![0];
  const heightIn = Number(box.match(/<a:ext cx="\d+" cy="(\d+)"/)![1]) / EMU;
  const widthIn = Number(box.match(/<a:ext cx="(\d+)"/)![1]) / EMU;
  assert.ok(widthIn > 0 && decor.at.rowSpan === 2);
  const size = Number(box.match(/sz="(\d+)"/)![1]) / 100;
  assert.ok(size <= heightIn * 72 * metrics.glyph.fill + 0.5, "no taller than the fill share of the box height");
  assert.ok(size >= heightIn * 72 * metrics.glyph.fill * 0.4, "and not tiny");
  assert.ok(!/<a:t>0[12]<\/a:t>/.test(third), "the other scenes' numbers are not on this slide");
  assert.match(xml[0], /<a:t>01<\/a:t>|<a:t>Hello world<\/a:t>/);
});

test("a glyph shrinks to fit the box width, and a headingWord or a literal is its own text", async () => {
  const style = clone(art);
  const decors = variantOf(style, "bullets", "sh-rows").decor!;
  decors[0].glyph = { source: "headingWord" };
  decors[0].at = { col: 20, row: 1, colSpan: 2, rowSpan: 2 };
  const { xml } = await slides([sceneOf("bullets", "sh-rows", { heading: "  Konfigurationsdatei lesen" })], style);
  assert.match(xml[0], /<a:t>Konfigurationsdatei<\/a:t>/, "the first word of the heading");
  const word = xml[0].match(/<p:sp>(?:(?!<\/p:sp>).)*?<a:t>Konfigurationsdatei<\/a:t>/s)![0];
  const [widthIn, heightIn] = [Number(word.match(/<a:ext cx="(\d+)"/)![1]) / EMU, Number(word.match(/<a:ext cx="\d+" cy="(\d+)"/)![1]) / EMU];
  const size = Number(word.match(/sz="(\d+)"/)![1]) / 100;
  const { metrics } = await loadLayoutData();
  assert.ok(size < heightIn * 72 * metrics.glyph.fill * 0.6, "well under the size that fills the box height");
  assert.ok(size * "Konfigurationsdatei".length * 0.5 <= widthIn * 72, "its width fits the box");
  const literal = await slides([sceneOf("title", "sh-column")], art);
  assert.match(literal.xml[0], /<a:t>A1<\/a:t>/);
});

test("a glyph with no text to draw draws nothing", async () => {
  const style = clone(art);
  variantOf(style, "bullets", "sh-rows").decor![0].glyph = { source: "headingWord" };
  const { xml } = await slides([sceneOf("bullets", "sh-rows", { heading: "   " })], style, false);
  assert.ok(!/wrap="none"/.test(xml[0]), "no glyph text box");
});

test("the motif decor is an SVG picture of the course motif: aspect kept, centred, nothing without one", async () => {
  const motif = art.artDirection!.motif!;
  const aspect = motif.aspect ?? 1;
  const { xml, svgs } = await slides([sceneOf("title", "sh-cell")], art);
  const decor = variantOf(art, "title", "sh-cell").decor!.find((d) => d.shape === "motif")!;
  assert.ok(decor);
  const motifSvg = svgs.find((s) => motif.nodes.length && s.includes('viewBox="0 0 100 100"') && !s.includes("stroke-dasharray"));
  assert.ok(motifSvg, "the motif is an SVG image");
  assert.ok(!/<script|onload|href/.test(motifSvg!));
  const picture = xml[0].match(/<p:pic>(?:(?!<\/p:pic>).)*descr="([^"]*)"(?:(?!<\/p:pic>).)*<a:off x="(\d+)" y="(\d+)"\/>\s*<a:ext cx="(\d+)" cy="(\d+)"\/>/gs)!;
  const motifPic = picture.map((p) => p.match(/descr="([^"]*)".*<a:off x="(\d+)" y="(\d+)"\/>\s*<a:ext cx="(\d+)" cy="(\d+)"/s)!).find((m) => m[1] === (motif.idea ?? "motif"))!;
  assert.ok(motifPic, "a picture alt-texted with the motif's idea");
  const [w, h] = [Number(motifPic[4]), Number(motifPic[5])];
  assert.ok(Math.abs(w / h - aspect) < 0.01, `aspect ${aspect} kept, got ${w / h}`);

  const noMotif = clone(art);
  noMotif.artDirection!.motif = undefined;
  const without = await slides([sceneOf("title", "sh-cell")], noMotif);
  assert.equal(without.svgs.length, svgs.length - 1, "no picture for the motif, the rest of the page is unchanged");
  const noArt = clone(art);
  noArt.artDirection = undefined;
  assert.equal((await slides([sceneOf("title", "sh-cell")], noArt)).svgs.length, without.svgs.length);
});

test("a pattern is one SVG picture in the shape's geometry, replacing the flat fill", async () => {
  const { xml, svgs } = await slides([sceneOf("bullets", "sh-quote", { lines: ["a quote", "more"] })], art);
  const decor = variantOf(art, "bullets", "sh-quote").decor![0];
  assert.equal(decor.pattern?.kind, "grid");
  assert.ok(svgs.some((s) => s.includes(`stroke="${art.palette.line}"`) && s.includes('opacity="0.35"')), "the grid in the line role at 0.35");
  assert.match(xml[0], /<a:off x="0" y="0"\/>\s*<a:ext cx="9144000" cy="5143500"\/>/, "a bleeding shape's picture covers the page");
  assert.ok(!/<a:srgbClr val="D5DED8"\/><\/a:solidFill><\/p:spPr>/.test(xml[0]), "no flat rectangle in the line role under it");

  const dots = await slides([sceneOf("code", "sh-code-wide", { code: "SELECT 1;" })], art);
  assert.ok(dots.svgs.some((s) => s.includes("stroke-dasharray") && s.includes("stroke-linecap=\"round\"")), "dots");

  const style = clone(art);
  variantOf(style, "bullets", "sh-quote").decor = [{ shape: "polygon", at: { col: 1, row: 1, colSpan: 12, rowSpan: 12 }, fill: "brand", points: "0,0 100,0 0,100", pattern: { kind: "diagonal", scale: 3 } }];
  const polygon = await slides([sceneOf("bullets", "sh-quote")], style);
  const svg = polygon.svgs.find((s) => s.includes("<clipPath"))!;
  assert.ok(svg, "a polygon's pattern is clipped to its points");
  assert.match(svg, /<polygon points="0,0 \d+(\.\d+)?,0 0,\d+(\.\d+)?"\/>/);
  assert.match(svg, new RegExp(`stroke="${art.palette.brand}"`));
});

test("emphasis: a frame is a bold accent outline, selected adds a handle at the bottom-right, an underline is a bar below the region", async () => {
  const { metrics } = await loadLayoutData();
  const e = metrics.emphasis;
  // title sh-cell: heading selected
  const selected = (await slides([sceneOf("title", "sh-cell")], art)).xml[0];
  const frame = selected.match(/<p:sp><p:nvSpPr><p:cNvPr id="\d+" name="Shape \d+"><\/p:cNvPr>(?:(?!<\/p:sp>).)*<a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="rect"><a:avLst><\/a:avLst><\/a:prstGeom><a:ln w="(\d+)"><a:solidFill><a:srgbClr val="([0-9A-F]{6})"/s)!;
  assert.equal(frame[4], accent, "accent role");
  assert.equal(Number(frame[3]), Math.round(e.stroke * 5.625 * 72 * 12700), "stroke width from the metrics");
  const handle = [...selected.matchAll(/<a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="rect"><a:avLst><\/a:avLst><\/a:prstGeom><a:solidFill><a:srgbClr val="E8A33D"\/>/g)];
  assert.equal(handle.length, 1, "one handle");
  assert.ok(Math.abs(Number(handle[0][1]) / EMU - e.handle * 5.625) < 0.002, "handle side from the metrics");
  const regionBox = (await slides([sceneOf("title", "sh-cell")], art)).xml[0].match(/<a:off x="(\d+)" y="(\d+)"\/><a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="roundRect"/)!;
  const outer = Number(frame[1]) - Number(regionBox[3]);
  assert.ok(Math.abs(outer / EMU - 2 * (e.outset * 5.625)) < 0.002, "the stroke centred on the box grown by outset");
  const offs = [...selected.matchAll(/<a:off x="(\d+)" y="(\d+)"\/><a:ext cx="(\d+)" cy="(\d+)"\/>/g)].map((m) => m.slice(1).map(Number));
  const frameBox = offs.find((o) => o[2] === Number(frame[1]) && o[3] === Number(frame[2]))!;
  const handleBox = offs.find((o) => o[2] === Number(handle[0][1]))!;
  assert.ok(Math.abs(handleBox[0] + handleBox[2] / 2 - (frameBox[0] + frameBox[2])) < 2 && Math.abs(handleBox[1] + handleBox[3] / 2 - (frameBox[1] + frameBox[3])) < 2, "centred on the frame's bottom-right corner");

  // bullets sh-tiles: heading underline
  const underlined = (await slides([sceneOf("bullets", "sh-tiles")], art)).xml[0];
  const heading = variantOf(art, "bullets", "sh-tiles").regions.find((r) => r.emphasis === "underline")!;
  assert.equal(heading.role, "heading");
  const bar = [...underlined.matchAll(/<a:off x="(\d+)" y="(\d+)"\/><a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="rect"><a:avLst><\/a:avLst><\/a:prstGeom><a:solidFill><a:srgbClr val="E8A33D"\/>/g)];
  assert.equal(bar.length, 1);
  assert.ok(Math.abs(Number(bar[0][4]) / EMU - e.underline.height * 5.625) < 0.002, "bar height from the metrics");
  const headingText = underlined.match(/<a:off x="(\d+)" y="(\d+)"\/><a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="rect"><a:avLst><\/a:avLst><\/a:prstGeom><a:noFill\/><a:ln><\/a:ln><\/p:spPr><p:txBody>(?:(?!<\/p:sp>).)*<a:t>Hello world/s)!;
  assert.equal(Number(bar[0][1]), Number(headingText[1]), "aligned to the region's start");
  assert.ok(Math.abs(Number(bar[0][3]) / Number(headingText[3]) - e.underline.width) < 0.005, "width is a share of the region's");
  // a bare heading is underlined under its text, as cinx-web does, so the bar sits inside the region's box
  const barTop = Number(bar[0][2]);
  const top = Number(headingText[2]);
  const bottom = top + Number(headingText[4]);
  assert.ok(barTop > top && barTop <= bottom + e.underline.gap * 5.625 * EMU + 2, "under the heading's text, within its box");

  // frame: no handle
  const style = clone(art);
  variantOf(style, "title", "sh-cell").regions[0].emphasis = "frame";
  const framed = (await slides([sceneOf("title", "sh-cell")], style)).xml[0];
  assert.equal([...framed.matchAll(/<a:ext cx="(\d+)" cy="\1"\/><\/a:xfrm><a:prstGeom prst="rect"><a:avLst><\/a:avLst><\/a:prstGeom><a:solidFill><a:srgbClr val="E8A33D"\/>/g)].length, 0, "a frame has no handle");
  assert.match(framed, new RegExp(`<a:ln w="${Math.round(e.stroke * 5.625 * 72 * 12700)}"><a:solidFill><a:srgbClr val="${accent}"`));
});

test("emphasis follows the region's turn, and a region without one draws no mark", async () => {
  const style = clone(art);
  const regions = variantOf(style, "title", "sh-cell").regions;
  regions[0].rotate = 6;
  const turned = (await slides([sceneOf("title", "sh-cell")], style)).xml[0];
  assert.ok((turned.match(/rot="360000"/g) ?? []).length >= 3, "text, frame and handle all turn by 6 degrees");
  const plain = clone(art);
  for (const r of variantOf(plain, "title", "sh-cell").regions) delete r.emphasis;
  assert.ok(!(await slides([sceneOf("title", "sh-cell")], plain)).xml[0].includes(`val="${accent}"/></a:solidFill><a:prstDash`), "no accent outline");
});

test("every variant of the sheet-art set draws a deck that opens, with and without the motif", async () => {
  const kinds: SceneKind[] = ["title", "bullets", "code", "compare", "takeaway"];
  const make = (style: LessonStyle) =>
    kinds.flatMap((kind) =>
      style.layoutSet!.variants[kind].map((v, i) =>
        sceneOf(kind, v.id, { id: `${kind}-${i}`, code: kind === "code" ? "SELECT 1;" : null, columns: kind === "compare" ? [{ title: "A", items: ["x"] }, { title: "B", items: ["y"] }] : null }),
      ),
    );
  for (const style of [art, { ...clone(art), artDirection: null }]) {
    const scenes = make(style);
    const { xml } = await slides(scenes, style);
    assert.equal(xml.length, scenes.length);
  }
});

test("a deck without any new field is drawn as before: the glyph, pattern and emphasis code does not touch it", async () => {
  const bare = clone(art);
  bare.artDirection = undefined;
  for (const kind of Object.keys(bare.layoutSet!.variants) as SceneKind[]) {
    for (const v of bare.layoutSet!.variants[kind]) {
      v.decor = (v.decor ?? []).filter((d) => d.shape !== "glyph" && d.shape !== "motif").map((d) => ({ ...d, pattern: undefined }));
      for (const r of v.regions) delete r.emphasis;
    }
  }
  const { xml, svgs } = await slides([sceneOf("title", "sh-cell")], bare, false);
  const { metrics } = await loadLayoutData();
  assert.ok(!xml[0].includes(`val="${accent}"`) && !/wrap="none"/.test(xml[0]));
  assert.ok(svgs.every((x) => !x.includes(`stroke-width="${metrics.pattern.stroke * 1000}"`)), "no pattern picture");
});

test("TC-AISR-12-06 the course motif is drawn on every page of the PPTX that carries one: title, tiles, code and takeaway", async () => {
  const scenes = [
    sceneOf("title", "sh-cell"),
    sceneOf("bullets", "sh-tiles", { lines: ["a"] }),
    sceneOf("code", "sh-code-cell", { code: "SELECT 1;" }),
    sceneOf("takeaway", "sh-recap-tiles"),
  ];
  const { xml } = await slides(scenes, art);
  assert.equal(xml.length, scenes.length);
  const idea = art.artDirection!.motif!.idea ?? "motif";
  xml.forEach((page, i) => assert.ok(page.includes(`descr="${idea}"`), `page ${i + 1} has the motif`));
});
