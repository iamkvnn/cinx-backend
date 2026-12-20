import assert from "node:assert/strict";
import { copyFile, mkdtemp } from "node:fs/promises";
import { readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { inflateSync } from "node:zlib";
import { test } from "node:test";
import JSZip from "jszip";
import { InvalidRequest, parseRequest } from "../src/request.ts";
import { buildPptx } from "../src/slides/pptx.ts";
import { grainPng, partsOf } from "../src/style/components.ts";
import { checkSvg, loadLayoutData, type LayoutData } from "../src/style/layout-data.ts";
import type { ComponentChoice, LayoutVariant, LessonScene, LessonStyle, SceneKind } from "../src/types.ts";
import { contractValidators, repoRoot, requestBody, scene } from "./fixtures.ts";

const dir = resolve(repoRoot, "contracts/lesson-style");
const clone = <T>(v: T): T => JSON.parse(JSON.stringify(v));
const art = JSON.parse(readFileSync(resolve(dir, "examples/sheet-art.json"), "utf8")) as LessonStyle;
const library = JSON.parse(readFileSync(resolve(dir, "components.json"), "utf8"));
const validators = contractValidators();
const H = 5.625;
const emu = (inches: number) => Math.round(inches * 914400);
const hex = (role: keyof LessonStyle["palette"]) => art.palette[role].replace("#", "").toUpperCase();

const variantOf = (style: LessonStyle, kind: SceneKind, id: string): LayoutVariant => style.layoutSet!.variants[kind].find((v) => v.id === id)!;
const sceneOf = (kind: SceneKind, layout: string, over: Partial<LessonScene> = {}) => scene({ id: layout, kind, heading: "Hello world", lines: ["first", "second", "third"], layout, narration: "n", ...over });
const picked = (components: ComponentChoice, over: Partial<LessonStyle> = {}): LessonStyle => ({ ...clone(art), ...over, artDirection: { ...clone(art.artDirection!), components } });

interface Built {
  xml: string[];
  zip: JSZip;
}
/** A deck of `scenes` in `style`; `data` swaps the shared data (a render with no components.json, say). */
async function deck(scenes: LessonScene[], style: LessonStyle, options: { data?: Partial<LayoutData>; logos?: { light?: Uint8Array } } = {}): Promise<Built> {
  const data = { ...(await loadLayoutData()), ...options.data };
  const zip = await JSZip.loadAsync(await buildPptx({ lessonTitle: "Lesson title", language: "en", scenes, style }, { data, ...(options.logos ? { logos: options.logos } : {}) }));
  const names = Object.keys(zip.files).filter((n) => /^ppt\/slides\/slide\d+\.xml$/.test(n)).sort((a, b) => Number(a.match(/\d+/)![0]) - Number(b.match(/\d+/)![0]));
  return { xml: await Promise.all(names.map((n) => zip.file(n)!.async("string"))), zip };
}
const count = (xml: string, pattern: RegExp) => (xml.match(pattern) ?? []).length;
const shapes = (xml: string) => count(xml, /<p:sp>/g);
/** The first shape (`<p:sp>`) whose text has a run `text`, and, when given, the typeface. */
const boxWith = (xml: string, text: string, typeface?: string) => {
  const sp = xml.match(/<p:sp>(?:(?!<\/p:sp>).)*<\/p:sp>/gs)!.find((x) => x.includes(`<a:t>${text}</a:t>`) && (!typeface || x.includes(`typeface="${typeface}"`)));
  assert.ok(sp, `a shape with the text ${text}`);
  return sp;
};
const offsetOf = (box: string) => ({ x: Number(box.match(/<a:off x="(\d+)" y="(\d+)"/)![1]), y: Number(box.match(/<a:off x="(\d+)" y="(\d+)"/)![2]) });
/** Four scenes, so that a slide's place in the deck (the progress, the page number) has something to differ from. */
const four = (kind: SceneKind, layout: string, over: Partial<LessonScene> = {}): LessonScene[] => [sceneOf("title", "sh-cell"), sceneOf(kind, layout, over), sceneOf("title", "sh-cell"), sceneOf("title", "sh-cell")];
const second = async (kind: SceneKind, layout: string, style: LessonStyle, over: Partial<LessonScene> = {}, options: Parameters<typeof deck>[2] = {}) => (await deck(four(kind, layout, over), style, options)).xml[1];

// ---------------------------------------------------------------- request

test("the components an art direction picks are kept for the page; an unknown id is not an error, and a bad shape is dropped", () => {
  const components = { frame: "tab", code: "terminal", card: "offset", list: "check", heading: "kicker" };
  const style = picked(components, { backdrop: "paper" });
  assert.ok(validators.style(style), JSON.stringify(validators.style.errors));
  const parsed = parseRequest(requestBody({ style })).style!;
  assert.deepEqual(parsed.artDirection!.components, components);
  assert.equal(parsed.backdrop, "paper");

  const ahead = parseRequest(requestBody({ style: picked({ frame: "ribbon", code: "paper" }) })).style!;
  assert.deepEqual(ahead.artDirection!.components, { frame: "ribbon", code: "paper" }, "an id a newer cinx-web knows is passed on as it is");
  const junk = { frame: 3, code: "Bad Id", card: "", list: "plain", heading: ["x"], margin: "wide" } as unknown as ComponentChoice;
  assert.deepEqual(parseRequest(requestBody({ style: picked(junk) })).style!.artDirection!.components, { list: "plain" }, "only the five parts, only id-shaped strings");
  assert.ok(!("components" in parseRequest(requestBody({ style: picked({}) })).style!.artDirection!), "an empty choice is no choice");
  assert.ok(!("components" in parseRequest(requestBody({ style: picked("flat" as never) })).style!.artDirection!), "not an object");
  assert.ok(!("components" in parseRequest(requestBody({ style: art })).style!.artDirection!), "absent stays absent");
  assert.throws(() => parseRequest(requestBody({ style: { ...clone(art), backdrop: "stars" } })), (e: unknown) => e instanceof InvalidRequest);
});

test("an id the library does not know draws the part's default; so does no pick at all, and no library", async () => {
  const lib = await loadLayoutData();
  assert.deepEqual(partsOf(art, lib.components), { frame: "classic", code: "card", card: "soft", list: "plain", heading: "plain" });
  assert.deepEqual(partsOf(picked({ frame: "ribbon", heading: "bar" }), lib.components), { frame: "classic", code: "card", card: "soft", list: "plain", heading: "bar" });
  assert.deepEqual(partsOf(picked({ frame: "ledger" }), null), { frame: "classic", code: "card", card: "soft", list: "plain", heading: "plain" }, "with no library every part keeps its default id");
  const scenes = four("bullets", "sh-tiles");
  const plain = (await deck(scenes, art)).xml;
  const bogus = (await deck(scenes, picked({ frame: "ribbon", code: "x", card: "y", list: "z", heading: "w" }))).xml;
  assert.deepEqual(bogus, plain, "the deck is the one with no choice");
});

test("components.json is read with the layout data, and a missing file only means no frame and the defaults", async () => {
  const lib = await loadLayoutData();
  assert.equal(lib.components!.frame.default, "classic");
  assert.equal(lib.components!.frame.styles.length, 5);
  assert.equal(lib.components!.background.numbers.margin, library.background.numbers.margin);
  const bare = await mkdtemp(join(tmpdir(), "render-style-"));
  await copyFile(join(dir, "layout-metrics.json"), join(bare, "layout-metrics.json"));
  assert.equal((await loadLayoutData(bare)).components, null);
});

// ---------------------------------------------------------------- frame

test("the classic frame is the default: brand mark, lesson title, one progress segment per scene and the page number as a fraction", async () => {
  const xml = await second("bullets", "sh-rows", art);
  assert.equal(count(xml, new RegExp(`cy="${emu(0.031)}"`, "g")), 4, "a segment for each of the four scenes");
  assert.match(xml, /<a:t>Lesson title<\/a:t>/);
  assert.match(xml, /<a:t>Bảng tính<\/a:t>/, "no logo: the brand's name beside its initial");
  assert.match(xml, /<a:t>B<\/a:t>/);
  assert.match(xml, /<a:t>02<\/a:t>/);
  assert.match(xml, /<a:t> \/ 04<\/a:t>/);
  const accent = count(xml, new RegExp(`<a:ext cx="\\d+" cy="${emu(0.031)}"/></a:xfrm><a:prstGeom prst="roundRect"><a:avLst><a:gd name="adj" fmla="val \\d+"/></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("accent")}"`, "g"));
  assert.equal(accent, 1, "this scene's segment is the accent, the scenes before it the brand colour, the rest the track");
  const track = count(xml, new RegExp(`cy="${emu(0.031)}"/></a:xfrm><a:prstGeom prst="roundRect"><a:avLst><a:gd name="adj" fmla="val \\d+"/></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("line")}"`, "g"));
  assert.equal(track, 2);
  const first = await deck(four("bullets", "sh-rows"), art);
  assert.match(first.xml[0], /<a:t>01<\/a:t>/);
});

test("a render with no components.json draws no frame", async () => {
  const xml = await second("bullets", "sh-rows", art, {}, { data: { components: null } });
  assert.ok(!xml.includes(`cy="${emu(0.031)}"`) && !/Lesson title/.test(xml));
});

test("ledger: a progress line on the top edge, the brand where there is no logo as the lesson title bottom left, large page numerals", async () => {
  const xml = await second("bullets", "sh-rows", picked({ frame: "ledger" }));
  const line = emu(library.frame.numbers.line * H);
  assert.equal(count(xml, new RegExp(`cy="${line}"`, "g")), 2, "the track and its filled part");
  assert.ok(!xml.includes(`cy="${emu(0.031)}"`), "no segments");
  assert.equal(count(xml, /<a:t>Lesson title<\/a:t>/g), 1, "the lesson takes the brand's place: shown once");
  assert.ok(!/<a:t>Bảng tính<\/a:t>/.test(xml), "no owner's name");
  const numeral = xml.match(/<a:t>02<\/a:t>/);
  assert.ok(numeral);
  assert.match(xml, new RegExp(`sz="${Math.round(library.frame.numbers.large * H * 72 * 2) * 50}"`), "numerals as large as the library says");
  assert.ok(!/<a:t> \/ 04<\/a:t>/.test(xml), "no fraction");
  const filled = xml.match(new RegExp(`<a:off x="\\d+" y="(\\d+)"/><a:ext cx="(\\d+)" cy="${line}"/>`, "g"))!;
  assert.ok(Number(filled[0].match(/y="(\d+)"/)![1]) < emu(0.3), "on the top edge");
  const width = (i: number) => Number(filled[i].match(/cx="(\d+)"/)![1]);
  assert.ok(Math.abs(width(1) / width(0) - 2 / 4) < 0.01, "the second of four scenes is half-way");
});

test("margin: progress as dots, the lesson title and the page number together bottom left, the brand top right", async () => {
  const xml = await second("bullets", "sh-rows", picked({ frame: "margin" }));
  const dot = emu(library.frame.numbers.dot * H);
  assert.equal(count(xml, new RegExp(`<a:ext cx="${dot}" cy="${dot}"/>`, "g")), 4);
  const at = (text: string) => offsetOf(boxWith(xml, text, text === "02" ? "Courier New" : undefined)).x;
  assert.ok(at("Lesson title") < at("02") && at("02") < emu(3), "the lesson, then the page number, on the left");
  assert.ok(at("Bảng tính") > emu(7), "the brand on the right");
});

test("tab: the brand sits in a brand-coloured tab hanging from the top edge, and the page number is a pill", async () => {
  const xml = await second("bullets", "sh-rows", picked({ frame: "tab" }));
  const tab = xml.match(/<a:off x="\d+" y="0"\/><a:ext cx="(\d+)" cy="(\d+)"\/><\/a:xfrm><a:prstGeom prst="round2SameRect">/)!;
  assert.ok(tab, "a tab shape from y 0");
  assert.equal(Number(tab[2]), emu(library.frame.numbers.tab.height * H));
  assert.match(xml, /flipV="1"/, "turned over, so its bottom corners are the round ones");
  assert.match(xml, new RegExp(`prst="roundRect"(?:(?!</p:sp>).)*<a:srgbClr val="${hex("brand")}"(?:(?!</p:sp>).)*<a:t>02 / 04</a:t>`, "s"), "the pill: brand fill, one text");
  assert.equal(count(xml, new RegExp(`cy="${emu(0.031)}"`, "g")), 4, "segments bottom left");
});

test("minimal: only the page number, and nothing else of the frame", async () => {
  const xml = await second("bullets", "sh-rows", picked({ frame: "minimal" }));
  assert.ok(boxWith(xml, "02", "Courier New"), "the page number, in mono");
  assert.ok(!/Lesson title|Bảng tính|<a:t>B<\/a:t>/.test(xml) && !xml.includes(`cy="${emu(0.031)}"`));
});

test("a logo takes the brand's place, its dark variant on a dark spot, and the lesson title keeps its own place", async () => {
  const png = Uint8Array.from(Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAQAAAACCAYAAAB/qH1jAAAAEklEQVR4nGP8z8Dwn4EIwDiqEAAmpAMSdjTg5QAAAABJRU5ErkJggg==", "base64"));
  const xml = await second("bullets", "sh-rows", art, {}, { logos: { light: png } });
  assert.ok(!/<a:t>Bảng tính<\/a:t>/.test(xml), "the picture, not the name");
  const picture = xml.match(/<p:pic>(?:(?!<\/p:pic>).)*<a:ext cx="(\d+)" cy="(\d+)"\/>/s)!;
  assert.equal(Number(picture[2]), emu(library.frame.numbers.mark * H), "as tall as the mark");
  assert.ok(Math.abs(Number(picture[1]) - Number(picture[2]) * 2) <= 2, "in the picture's own proportions (4 by 2)");
  assert.match(xml, /<a:t>Lesson title<\/a:t>/);
});

test("on a dark page the frame takes white, as in cinx-web", async () => {
  const style = clone(art);
  variantOf(style, "bullets", "sh-rows").background = "deep";
  const xml = await second("bullets", "sh-rows", style);
  assert.match(boxWith(xml, "02", "Courier New"), /<a:srgbClr val="FFFFFF"\/>/, "the number is white, not the palette's ink");
  const light = await second("bullets", "sh-rows", art);
  assert.ok(!/<a:srgbClr val="FFFFFF"\/>/.test(boxWith(light, "02", "Courier New")));
});

// ---------------------------------------------------------------- paper

test("the paper backdrop is a grain picture over the plain page and a faint accent rule down the left margin", async () => {
  const grainBytes = grainPng(library.background.numbers.grain).byteLength;
  const grains = async (built: Built) => {
    const sizes = await Promise.all(Object.keys(built.zip.files).filter((n) => /^ppt\/media\/.*\.png$/.test(n)).map(async (n) => (await built.zip.file(n)!.async("uint8array")).byteLength));
    return sizes.filter((size) => size === grainBytes).length;
  };
  const scenes = [sceneOf("bullets", "sh-rows"), sceneOf("bullets", "sh-rows"), sceneOf("title", "sh-column"), sceneOf("bullets", "sh-rows")];
  const paper = await deck(scenes, { ...clone(art), backdrop: "paper" });
  assert.equal(await grains(paper), 3, "on the three pages with the plain background, not the deep one");
  assert.match(paper.xml[1], /<p:pic>/);
  const rule = paper.xml[1].match(new RegExp(`<a:off x="${emu(library.background.numbers.margin * H)}" y="0"/><a:ext cx="${emu(0.012)}" cy="${emu(H)}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("accent")}"><a:alpha val="55000"/>`));
  assert.ok(rule, "the margin rule in the accent at 55%");
  const plain = await deck(four("bullets", "sh-rows"), art);
  assert.equal(await grains(plain), 0, "no grain without paper");
  assert.ok(!paper.xml[2].includes("<p:pic>"), "a deep page gets no paper");
});

test("the grain is a small deterministic PNG of black specks at four strengths of transparency", () => {
  const png = grainPng(library.background.numbers.grain);
  assert.deepEqual([...png.subarray(0, 8)], [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const buf = Buffer.from(png);
  assert.equal(buf.readUInt32BE(16), 640);
  assert.equal(buf.readUInt32BE(20), 360);
  assert.equal(buf[24], 2, "2 bits a pixel");
  assert.equal(buf[25], 3, "palette");
  assert.ok(png.byteLength < 120_000, `${png.byteLength} bytes`);
  assert.deepEqual([...grainPng(library.background.numbers.grain)], [...png], "the same every time");
  const idat = buf.indexOf("IDAT");
  const raw = inflateSync(buf.subarray(idat + 4, idat + 4 + buf.readUInt32BE(idat - 4)));
  assert.equal(raw.length, (160 + 1) * 360, "a filter byte and 160 bytes of pixels a row");
  const trns = buf.indexOf("tRNS");
  const alphas = [...buf.subarray(trns + 4, trns + 8)];
  assert.equal(alphas[0], 0);
  assert.ok(alphas[3] > 0 && alphas[3] <= 20, "faint");
});

// ---------------------------------------------------------------- code

const codeScene = { code: "SELECT 1;\nWHERE x = 'a'\n", lines: ["note"] };
const codeBox = (xml: string) => xml.match(/<p:sp>(?:(?!<\/p:sp>).)*<a:latin typeface="Courier New"(?:(?!<\/p:sp>).)*?<\/p:sp>/s)![0];

test("terminal code: a bar with three dots in the accent, keyword and string colours above the dark code, which starts below it", async () => {
  const card = await second("code", "sh-code-wide", art, codeScene);
  const xml = await second("code", "sh-code-wide", picked({ code: "terminal" }), codeScene);
  assert.match(xml, /prst="round2SameRect"/);
  const dot = emu(library.code.numbers.dot * H);
  const dots = [...xml.matchAll(new RegExp(`<a:ext cx="${dot}" cy="${dot}"/></a:xfrm><a:prstGeom prst="ellipse"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="(\\w+)"`, "g"))].map((m) => m[1]);
  assert.deepEqual(dots, [hex("accent"), hex("keyword"), hex("string")]);
  const inset = (x: string) => Number(codeBox(x).match(/tIns="(\d+)"/)![1]);
  assert.ok(inset(xml) - inset(card) >= emu(library.code.numbers.bar * H) - 2, "the code makes room for the bar");
  assert.ok(!/round2SameRect/.test(card));
});

test("numbered code: a gutter of line numbers beside the code, in a second text box with the same size and spacing", async () => {
  const xml = await second("code", "sh-code-wide", picked({ code: "numbered" }), codeScene);
  const gutter = xml.match(/<p:sp>(?:(?!<\/p:sp>).)*?<a:t>1<\/a:t>(?:(?!<\/p:sp>).)*?<a:t>2<\/a:t>(?:(?!<\/p:sp>).)*?<\/p:sp>/s)![0];
  assert.match(gutter, /algn="r"/);
  assert.equal(gutter.match(/sz="(\d+)"/)![1], codeBox(xml).match(/sz="(\d+)"/)![1]);
  assert.ok(!/<a:t>3<\/a:t>/.test(gutter), "two lines, two numbers: a trailing newline is not a line");
  assert.ok(Number(codeBox(xml).match(/lIns="(\d+)"/)![1]) >= emu(0.05 * H), "the code starts after the gutter");
});

test("paper code: no box, ink text, brand keywords in bold, muted strings, line numbers in the margin", async () => {
  const xml = await second("code", "sh-code-wide", picked({ code: "paper" }), codeScene);
  const box = codeBox(xml);
  assert.match(box, /<a:noFill\/>/, "no box");
  assert.match(box, new RegExp(`<a:rPr[^>]* b="1"[^>]*><a:solidFill><a:srgbClr val="${hex("brand")}"/></a:solidFill>(?:(?!</a:r>).)*<a:t>SELECT</a:t>`, "s"), "a keyword");
  assert.match(box, new RegExp(`<a:srgbClr val="${hex("muted")}"/></a:solidFill>(?:(?!</a:r>).)*<a:t>&apos;a&apos;</a:t>`, "s"), "a string");
  assert.match(box, new RegExp(`<a:srgbClr val="${hex("ink")}"/></a:solidFill>(?:(?!</a:r>).)*<a:t> = </a:t>`, "s"), "the rest in ink");
  assert.match(xml, new RegExp(`<a:srgbClr val="${hex("muted")}"/></a:solidFill>(?:(?!</p:sp>).)*<a:t>1</a:t>(?:(?!</p:sp>).)*<a:t>2</a:t>`, "s"), "numbers");
});

test("slab code: a square dark block with a thick accent rule down its left edge", async () => {
  const xml = await second("code", "sh-code-wide", picked({ code: "slab" }), codeScene);
  assert.match(codeBox(xml), /prst="rect"/);
  assert.match(xml, new RegExp(`<a:ext cx="${emu(library.code.numbers.rule * H)}" cy="\\d+"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("accent")}"/>`));
});

// ---------------------------------------------------------------- cards

test("card styles: flat is square, outline has no fill and an ink border, offset adds a hard shadow shape, tab a brand strip", async () => {
  const lines = ["a", "b", "c", "d"];
  const of = (card: string) => second("bullets", "sh-tiles", picked({ card } as ComponentChoice), { lines });
  const soft = await of("soft");
  const flat = await of("flat");
  const outline = await of("outline");
  const offset = await of("offset");
  const tab = await of("tab");
  const cardsOf = (xml: string) => count(xml, new RegExp(`<a:srgbClr val="${hex("surface")}"/></a:solidFill><a:ln`, "g"));
  assert.ok(cardsOf(soft) >= 4);
  assert.equal(count(soft, /prst="roundRect"/g) - count(flat, /prst="roundRect"/g), 4, "flat: the four cards are square");
  assert.equal(cardsOf(flat), cardsOf(soft));
  assert.equal(cardsOf(outline), cardsOf(soft) - 4, "outline: the four cards have no fill");
  assert.ok(count(outline, new RegExp(`<a:ln w="${Math.round(library.card.numbers.border * H * 72 * 12700)}"><a:solidFill><a:srgbClr val="${hex("ink")}"/>`, "g")) >= 4, "a thin ink border");
  assert.equal(shapes(offset) - shapes(soft), 4, "offset: a shadow shape behind each card");
  assert.equal(count(offset, new RegExp(`<a:ln w="${Math.round(library.card.numbers.firm * H * 72 * 12700)}"><a:solidFill><a:srgbClr val="${hex("ink")}"/>`, "g")), 4, "a firm ink border");
  const shift = emu(library.card.numbers.offset * H);
  const shadow = [...offset.matchAll(new RegExp(`<a:off x="(\\d+)" y="(\\d+)"/><a:ext cx="(\\d+)" cy="(\\d+)"/></a:xfrm><a:prstGeom prst="\\w+">(?:<a:avLst>(?:(?!</a:avLst>).)*</a:avLst>|<a:avLst></a:avLst>)</a:prstGeom><a:solidFill><a:srgbClr val="${hex("ink")}"/></a:solidFill><a:ln></a:ln>`, "g"))];
  assert.equal(shadow.length, 4);
  const front = offset.match(new RegExp(`<a:off x="${Number(shadow[0][1]) - shift}" y="${Number(shadow[0][2]) - shift}"/><a:ext cx="${shadow[0][3]}" cy="${shadow[0][4]}"/>`));
  assert.ok(front, "each shadow is its card moved right and down by the library's offset");
  assert.equal(shapes(tab) - shapes(soft), 4, "tab: a strip on each card");
  assert.equal(count(tab, new RegExp(`<a:ext cx="\\d+" cy="${emu(library.card.numbers.strip * H)}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("brand")}"/>`, "g")), 4);
});

test("an outline card on a dark page keeps its fill, and an offset card's shadow turns accent", async () => {
  const style = (card: string) => {
    const s = picked({ card } as ComponentChoice);
    variantOf(s, "bullets", "sh-tiles").background = "deep";
    return s;
  };
  const outline = await second("bullets", "sh-tiles", style("outline"), { lines: ["a", "b"] });
  assert.ok(count(outline, new RegExp(`<a:srgbClr val="${hex("surface")}"/></a:solidFill><a:ln`, "g")) >= 2, "the two cards keep their surface fill");
  const offset = await second("bullets", "sh-tiles", style("offset"), { lines: ["a", "b"] });
  assert.match(offset, new RegExp(`<a:srgbClr val="${hex("accent")}"/></a:solidFill><a:ln></a:ln></p:spPr>`));
});

// ---------------------------------------------------------------- lists

/** A stack of numbered points on the page itself: no surface, so every list style shows. */
const listed = (choice: string) => {
  const style = picked({ list: choice } as ComponentChoice);
  const lines = variantOf(style, "bullets", "sh-rows").regions.find((r) => r.role === "lines")!;
  lines.items = { flow: "stack", marker: "number" };
  return style;
};
const points = ["one", "two", "three"];

test("numerals: the numbers are large light numerals in mono, two digits, in the brand colour", async () => {
  const plain = await second("bullets", "sh-rows", listed("plain"), { lines: points });
  const xml = await second("bullets", "sh-rows", listed("numerals"), { lines: points });
  const numeral = boxWith(xml, "01");
  assert.match(numeral, /typeface="Courier New"/);
  assert.ok(!/ b="1"/.test(numeral), "light, not bold");
  assert.match(numeral, new RegExp(`<a:srgbClr val="${hex("brand")}"/>`));
  const size = (box: string) => Number(box.match(/sz="(\d+)"/)![1]);
  assert.ok(Math.abs(size(numeral) / size(boxWith(xml, "one")) - library.list.numbers.numeral) < 0.1, "1.6 times the text");
  assert.ok(offsetOf(boxWith(xml, "one")).x - offsetOf(boxWith(plain, "one")).x > emu(0.1), "the text starts after the wider slot");
});

test("dash: numbers are followed by a slash, and a dot becomes a short accent dash", async () => {
  const numbers = await second("bullets", "sh-rows", listed("dash"), { lines: points });
  assert.match(numbers, /<a:t>1\/<\/a:t>/);
  const style = picked({ list: "dash" });
  variantOf(style, "bullets", "sh-rows").regions.find((r) => r.role === "lines")!.items = { flow: "stack", marker: "dot" };
  const xml = await second("bullets", "sh-rows", style, { lines: points });
  const dash = emu(library.list.numbers.dash * H);
  assert.equal(count(xml, new RegExp(`<a:ext cx="${dash}" cy="${emu(library.list.numbers.hairline * 2.4 * H)}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("accent")}"/>`, "g")), 3);
  assert.equal(count(xml, /prst="ellipse"/g), 0, "no round dots");
});

test("check: a dot becomes a small check box in the brand colour, as a picture", async () => {
  const style = picked({ list: "check" });
  variantOf(style, "bullets", "sh-rows").regions.find((r) => r.role === "lines")!.items = { flow: "stack", marker: "dot" };
  const built = await deck(four("bullets", "sh-rows", { lines: points }), style);
  const svgs = await Promise.all(Object.keys(built.zip.files).filter((n) => /^ppt\/media\/.*\.svg$/.test(n)).map((n) => built.zip.file(n)!.async("string")));
  assert.equal(svgs.filter((s) => s === checkSvg(hex("brand"))).length, 3, "one for each point");
  assert.match(built.xml[1], new RegExp(`<a:ext cx="${emu(library.list.numbers.check * H)}" cy="${emu(library.list.numbers.check * H)}"/>`));
  assert.match(checkSvg(hex("brand")), /<rect x="2" y="2" width="20" height="20" rx="4"\/><path d="M7 12.5l3.2 3.2L17 9"\/>/);
});

test("rows: a hairline under every point but the last, across the region", async () => {
  const plain = await second("bullets", "sh-rows", listed("plain"), { lines: points });
  const xml = await second("bullets", "sh-rows", listed("rows"), { lines: points });
  const hair = emu(library.list.numbers.hairline * H);
  const rules = [...xml.matchAll(new RegExp(`<a:off x="(\\d+)" y="(\\d+)"/><a:ext cx="(\\d+)" cy="${hair}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("line")}"/>`, "g"))];
  assert.equal(rules.length, 2, "three points, two rules");
  assert.equal(rules[0][1], rules[1][1], "one left edge");
  assert.equal(rules[0][3], rules[1][3], "one width");
  assert.ok(Number(rules[1][2]) > Number(rules[0][2]));
  assert.equal(count(plain, new RegExp(`cy="${hair}"`, "g")), 0);
  // a list with item surfaces keeps no rules
  const tiles = await second("bullets", "sh-tiles", picked({ list: "rows" }), { lines: points });
  assert.equal(count(tiles, new RegExp(`cy="${hair}"`, "g")), 0);
});

// ---------------------------------------------------------------- headings

const rect = (xml: string, cx: number, cy: number, fill: string) => count(xml, new RegExp(`<a:ext cx="${cx}" cy="${cy}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${fill}"/>`, "g"));

test("underline heading: a short thick accent rule under the text", async () => {
  const n = library.heading.numbers.rule;
  const xml = await second("bullets", "sh-rows", picked({ heading: "underline" }));
  assert.equal(rect(xml, emu(n.width * H), emu(n.height * H), hex("accent")), 1);
  const plain = await second("bullets", "sh-rows", art);
  assert.equal(rect(plain, emu(n.width * H), emu(n.height * H), hex("accent")), 0);
});

test("bar heading: a brand bar down the left of the text, which moves right by the room the style takes", async () => {
  const n = library.heading.numbers.bar;
  const bar = await second("bullets", "sh-rows", picked({ heading: "bar" }));
  assert.equal(rect(bar, emu(n.width * H), Number(bar.match(new RegExp(`<a:ext cx="${emu(n.width * H)}" cy="(\\d+)"`))![1]), hex("brand")), 1);
  const at = (xml: string) => offsetOf(boxWith(xml, "Hello world")).x;
  const plain = await second("bullets", "sh-rows", art);
  assert.ok(Math.abs(at(bar) - at(plain) - emu(library.heading.styles.find((s: { id: string }) => s.id === "bar").takes.left * H)) <= 2);
});

test("kicker heading: a short accent dash and the scene number in spaced mono above the text", async () => {
  const xml = await second("bullets", "sh-rows", picked({ heading: "kicker" }));
  assert.equal(rect(xml, emu(0.22), emu(0.016), hex("accent")), 1);
  const number = boxWith(xml, "02", "Courier New");
  assert.match(number, / spc="\d+"/);
  assert.ok(offsetOf(boxWith(xml, "Hello world")).y - offsetOf(number).y > emu(0.1), "the heading is below the kicker");
});

test("number heading: the scene number in a brand-coloured square before the text", async () => {
  const side = emu(library.heading.numbers.badge.size * H);
  const xml = await second("bullets", "sh-rows", picked({ heading: "number" }));
  const badge = boxWith(xml, "02", "Courier New");
  assert.match(badge, new RegExp(`<a:ext cx="${side}" cy="${side}"/></a:xfrm><a:prstGeom prst="roundRect">(?:(?!</p:sp>).)*<a:srgbClr val="${hex("brand")}"/>`, "s"), "a square of the badge size, brand fill");
  assert.ok(offsetOf(boxWith(xml, "Hello world")).x > offsetOf(badge).x, "the heading after the badge");
});

// ---------------------------------------------------------------- logo corner and picked kinds (TC-AIS-13)

const LOGO_PNG = Uint8Array.from(Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAQAAAACCAYAAAB/qH1jAAAAEklEQVR4nGP8z8Dwn4EIwDiqEAAmpAMSdjTg5QAAAABJRU5ErkJggg==", "base64"));

test("TC-AIS-13-04 the minimal frame with a logo puts the logo in the bottom right of every page", async () => {
  const built = await deck(four("bullets", "sh-rows"), picked({ frame: "minimal" }), { logos: { light: LOGO_PNG } });
  assert.equal(built.xml.length, 4);
  built.xml.forEach((xml, i) => {
    const logo = xml.match(/<p:pic>(?:(?!<\/p:pic>).)*<\/p:pic>/gs)!.find((p) => p.includes(`descr="${art.name}"`));
    assert.ok(logo, `page ${i + 1} has the logo`);
    const [x, y, cx] = logo!.match(/<a:off x="(\d+)" y="(\d+)"\/>\s*<a:ext cx="(\d+)"/)!.slice(1).map(Number);
    assert.ok(y > emu(H * 0.7), `page ${i + 1}: in the bottom band`);
    assert.ok(x + cx > emu(7) && x + cx < emu(9.5), `page ${i + 1}: its right edge is at the right, not the left`);
  });
});

test("TC-AIS-13-06 the frame and heading picked in a request are drawn on every page of the PPTX", async () => {
  const style = parseRequest(requestBody({ style: picked({ frame: "minimal", heading: "bar" }) })).style!;
  const built = await deck(four("bullets", "sh-rows"), style);
  assert.equal(built.xml.length, 4);
  const barW = emu(library.heading.numbers.bar.width * H);
  const bars = new RegExp(`<a:ext cx="${barW}" cy="\\d+"/></a:xfrm><a:prstGeom prst="rect"><a:avLst></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="${hex("brand")}"/>`, "g");
  built.xml.forEach((xml, i) => {
    assert.ok(!/<a:t>Lesson title<\/a:t>/.test(xml), `page ${i + 1}: the minimal frame shows no lesson title`);
    assert.ok(count(xml, bars) >= 1, `page ${i + 1}: the bar heading`);
  });
});
