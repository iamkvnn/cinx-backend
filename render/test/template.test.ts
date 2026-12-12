import assert from "node:assert/strict";
import { test } from "node:test";
import JSZip from "jszip";
import PptxModule from "pptxgenjs";
import { mapFont } from "../src/template/colors.ts";
import { autoMap } from "../src/template/map.ts";
import { parseXml, TemplateError } from "../src/template/ooxml.ts";
import { readTemplate } from "../src/template/read.ts";
import type { TemplateFailureCode } from "../src/types.ts";
import { buildTemplate, editPackage, JPEG_BYTES, PNG_BYTES, picture, rect, scheme, solid, standardLayouts, xfrm } from "./template-fixtures.ts";

const prefix = "brand/u1/t1";
const read = (bytes: Uint8Array) => readTemplate(bytes, { outputPrefix: prefix });

async function refused(bytes: Uint8Array, code: TemplateFailureCode) {
  await assert.rejects(read(bytes), (err: unknown) => err instanceof TemplateError && err.code === code, code);
}

const zeros = (mb: number) => Buffer.alloc(mb * 1024 * 1024);

test("an OLE compound file (password-protected or an old .ppt) is refused as ENCRYPTED, before any unzip", async () => {
  await refused(Buffer.concat([Buffer.from([0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1]), Buffer.alloc(600)]), "ENCRYPTED");
});

test("a macro project or a macro-enabled content type is refused as MACROS", async () => {
  await refused(await buildTemplate({ parts: { "ppt/vbaProject.bin": "binary" } }), "MACROS");
  await refused(await buildTemplate({ parts: { "ppt/embeddings/VBAProject.BIN": "binary" } }), "MACROS");
  await refused(await buildTemplate({ main: "application/vnd.ms-powerpoint.template.macroEnabled.main+xml" }), "MACROS");
});

test("a package with more than 2000 entries is TOO_LARGE, and the count is judged before the zip library builds an object per entry", async () => {
  const parts = Object.fromEntries(Array.from({ length: 2001 }, (_, i) => [`ppt/media/f${i}.png`, "x"]));
  await refused(await buildTemplate({ parts }), "TOO_LARGE");
});

test("an entry over 50 MB, or a package over 200 MB, once inflated is TOO_LARGE", async () => {
  await refused(await buildTemplate({ parts: { "ppt/media/big.png": zeros(51) } }), "TOO_LARGE");
  const block = zeros(45);
  await refused(await buildTemplate({ parts: Object.fromEntries([1, 2, 3, 4, 5].map((i) => [`ppt/media/b${i}.png`, block])) }), "TOO_LARGE");
});

test("an entry whose header lies about its size is stopped while it inflates", async () => {
  const bytes = Buffer.from(await buildTemplate({ parts: { "ppt/presentation.xml": zeros(60) } }));
  // the central directory entry claims 100 bytes; the stream still holds 60 MB
  const name = Buffer.from("ppt/presentation.xml");
  let patched = 0;
  for (let i = 0; i + 46 < bytes.length; i++) {
    if (bytes.readUInt32LE(i) === 0x02014b50 && bytes.subarray(i + 46, i + 46 + name.length).equals(name)) {
      bytes.writeUInt32LE(100, i + 24);
      patched++;
    }
  }
  assert.equal(patched, 1);
  await refused(bytes, "TOO_LARGE");
});

test("a broken zip is INVALID_FILE", async () => {
  await refused(Buffer.from("this is not a presentation at all, just some text of enough length"), "INVALID_FILE");
  await refused(Buffer.concat([Buffer.from("PK\x03\x04"), Buffer.alloc(200, 7)]), "INVALID_FILE");
  const good = Buffer.from(await buildTemplate());
  await refused(good.subarray(0, good.length - 40), "INVALID_FILE");
});

test("a package without a slide master is NO_MASTER, and so is a master with no layout", async () => {
  const noMaster = await editPackage(await buildTemplate(), (zip) => {
    for (const n of Object.keys(zip.files)) if (n.includes("slideMasters")) zip.remove(n);
  });
  await refused(noMaster, "NO_MASTER");
  await refused(await buildTemplate({ layouts: [] }), "NO_MASTER");
});

test("a DOCTYPE or an entity is never parsed: the part is refused, not expanded", async () => {
  const bomb = `<?xml version="1.0"?><!DOCTYPE p [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;">]><p:presentation xmlns:p="x">&b;</p:presentation>`;
  const bytes = await editPackage(await buildTemplate(), (zip) => void zip.file("ppt/presentation.xml", bomb));
  await refused(bytes, "INVALID_FILE");
  assert.throws(() => parseXml(bomb), (e: unknown) => e instanceof TemplateError && e.code === "INVALID_FILE");
  assert.equal(parseXml('<a:t xmlns:a="x">&lt;b&gt;</a:t>').text, "&lt;b&gt;", "entities in a value are left as text, not expanded");
});

test("a portrait slide is not a lesson slide", async () => {
  await refused(await buildTemplate({ size: { cx: 6858000, cy: 9144000 } }), "READ_FAILED");
});

test("the slide size, the theme and the layouts of the master are read in the master's order", async () => {
  const result = await read(await buildTemplate());
  assert.equal(result.aspect, 1.7778);
  assert.deepEqual(result.layouts.map((l) => [l.index, l.name]), standardLayouts().map((l, i) => [i, l.name]));
  assert.deepEqual(result.layoutTypes, ["title", "obj", "secHead", "twoObj", "titleOnly", "blank"]);
  assert.deepEqual(result.theme.colors, ["#000000", "#FFFFFF", "#1F2A44", "#F2F2F2", "#0088CC", "#FF6B4A", "#2E8B57", "#FFC000", "#7030A0", "#00B0F0"]);
  assert.deepEqual(result.theme.fonts, ["Montserrat", "Calibri"]);
});

test("placeholders keep their own box, or take the master's of the same kind, with size, face, colour and alignment through the cascade", async () => {
  const { layouts } = await read(await buildTemplate());
  const [titleSlide, content] = layouts;
  const ctr = titleSlide.texts.find((t) => t.role === "title")!;
  assert.deepEqual(ctr.box, { x: 0.125, y: 0.1637, w: 0.75, h: 0.3481 });
  assert.equal(ctr.size, 0.1111, "the layout's own 60 pt on a 7.5 in slide");
  assert.equal(ctr.align, "center");
  assert.equal(ctr.font, "jakarta", "Montserrat through +mj-lt");
  const sub = titleSlide.texts.find((t) => t.role === "subtitle")!;
  assert.equal(sub.size, 0.0519, "28 pt from the master's body style");

  const title = content.texts.find((t) => t.role === "title")!;
  assert.deepEqual(title.box, { x: 0.0688, y: 0.0532, w: 0.8625, h: 0.1933 }, "no box on the layout: the master's title box");
  assert.equal(title.size, 0.0815);
  assert.equal(title.bold, true);
  assert.equal(title.color, "#1F2A44", "tx2 through the colour map to dk2");
  const body = content.texts.find((t) => t.role === "body")!;
  assert.deepEqual(body.box, { x: 0.0688, y: 0.2662, w: 0.8625, h: 0.6345 });
  assert.equal(body.font, "noto-sans", "Calibri through +mn-lt");
  assert.equal(body.color, "#000000");
  const two = layouts[3].texts.filter((t) => t.role === "body");
  assert.equal(two.length, 2);
  assert.ok(two[0].box.x < two[1].box.x, "two columns, side by side");
});

test("every replaced font is listed once, and a face that already is a listed one is not a replacement", async () => {
  const result = await read(await buildTemplate({ themeFonts: { major: "Georgia", minor: "Noto Sans" } }));
  assert.deepEqual(result.replacedFonts, [{ from: "Georgia", to: "noto-serif" }]);
  assert.equal(result.layouts[1].texts.find((t) => t.role === "title")!.font, "noto-serif");
  const montserrat = await read(await buildTemplate());
  assert.deepEqual(montserrat.replacedFonts, [{ from: "Montserrat", to: "jakarta" }, { from: "Calibri", to: "noto-sans" }]);
});

test("fonts map to the four listed faces", () => {
  const cases: [string, string][] = [
    ["Times New Roman", "noto-serif"], ["Georgia", "noto-serif"], ["Cambria", "noto-serif"], ["Playfair Display", "noto-serif"], ["Noto Serif", "noto-serif"],
    ["Calibri", "noto-sans"], ["Arial", "noto-sans"], ["Helvetica Neue", "noto-sans"], ["Segoe UI", "noto-sans"], ["Roboto", "noto-sans"], ["Open Sans", "noto-sans"], ["Source Sans Pro", "noto-sans"], ["DejaVu Sans Serif Condensed", "noto-sans"], ["Unknown Face", "noto-sans"],
    ["Montserrat", "jakarta"], ["Poppins", "jakarta"], ["Inter", "jakarta"], ["Century Gothic", "jakarta"], ["Plus Jakarta Sans", "jakarta"],
    ["Be Vietnam Pro", "bevietnam"], ["Be Vietnam", "bevietnam"], ["SVN-Gilroy", "bevietnam"], ["UTM Avo", "bevietnam"],
  ];
  for (const [family, id] of cases) assert.equal(mapFont(family), id, family);
});

test("plain shapes keep their box and their fills and strokes, resolved through the theme", async () => {
  const bytes = await buildTemplate({
    layouts: [{
      name: "Decorated", type: "obj", phs: [{ type: "title" }, { idx: 1 }],
      shapes: [
        rect(10, [0, 0, 6096000, 685800], solid("FF0000")),
        rect(11, [0, 685800, 6096000, 685800], scheme("accent1", `<a:lumMod val="50000"/>`), "roundRect"),
        rect(12, [6096000, 0, 3048000, 1371600], `<a:noFill/>`, "ellipse", `<a:ln><a:solidFill><a:schemeClr val="accent2"/></a:solidFill></a:ln>`),
        rect(13, [0, 6400000, 12192000, 0], `<a:noFill/>`, "line", `<a:ln><a:solidFill><a:srgbClr val="00FF00"/></a:solidFill></a:ln>`),
        rect(14, [0, 0, 100, 100], `<a:noFill/>`, "rect"),
        rect(15, [0, 0, 100, 100], solid("123456"), "star5"),
      ].join(""),
    }],
  });
  const result = await read(bytes);
  assert.deepEqual(result.layouts[0].shapes, [
    { type: "rect", box: { x: 0, y: 0, w: 0.5, h: 0.1 }, fill: "#FF0000" },
    { type: "roundRect", box: { x: 0, y: 0.1, w: 0.5, h: 0.1 }, fill: "#004466" },
    { type: "ellipse", box: { x: 0.5, y: 0, w: 0.25, h: 0.2 }, stroke: "#FF6B4A" },
    { type: "line", box: { x: 0, y: 0.9332, w: 1, h: 0 }, stroke: "#00FF00" },
  ]);
  assert.deepEqual(result.warnings, ["UNSUPPORTED_SHAPE"], "the star is not kept and says so; an invisible rectangle is dropped quietly");
});

test("a shape style (fillRef, lnRef) colours a shape that has no fill of its own", async () => {
  const styled = `<p:sp><p:nvSpPr><p:cNvPr id="9" name="s"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>${xfrm(0, 0, 1219200, 685800)}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr><p:style><a:lnRef idx="2"><a:schemeClr val="accent3"/></a:lnRef><a:fillRef idx="1"><a:schemeClr val="accent2"/></a:fillRef></p:style></p:sp>`;
  const result = await read(await buildTemplate({ layouts: [{ name: "S", type: "obj", phs: [{ type: "title" }, { idx: 1 }], shapes: styled }] }));
  assert.deepEqual(result.layouts[0].shapes, [{ type: "rect", box: { x: 0, y: 0, w: 0.1, h: 0.1 }, fill: "#FF6B4A", stroke: "#2E8B57" }]);
});

test("the master's decoration is drawn under each layout unless the layout hides it", async () => {
  const bytes = await buildTemplate({
    masterShapes: rect(20, [0, 6400000, 12192000, 458000], solid("112233")),
    layouts: [
      { name: "Shows", type: "obj", phs: [{ type: "title" }, { idx: 1 }], shapes: rect(21, [0, 0, 1219200, 685800], solid("445566")) },
      { name: "Hides", type: "obj", phs: [{ type: "title" }], showMasterSp: false, shapes: rect(22, [0, 0, 1219200, 685800], solid("778899")) },
    ],
  });
  const { layouts } = await read(bytes);
  assert.deepEqual(layouts[0].shapes.map((s) => s.fill), ["#112233", "#445566"]);
  assert.deepEqual(layouts[1].shapes.map((s) => s.fill), ["#778899"]);
});

test("pictures and a picture background are extracted as PNG or JPEG under the output prefix; EMF, WMF and SVG are skipped with a warning", async () => {
  const bytes = await buildTemplate({
    layouts: [{
      name: "Branded", type: "obj", phs: [{ type: "title" }, { idx: 1 }],
      bg: `<p:bg><p:bgPr><a:blipFill><a:blip r:embed="rId7"/></a:blipFill><a:effectLst/></p:bgPr></p:bg>`,
      media: { rId2: "logo.png", rId3: "photo.jpeg", rId4: "clip.emf", rId5: "vector.svg", rId6: "logo-again.png", rId7: "wall.png" },
      shapes: [picture(30, "rId2", [609600, 609600, 1219200, 685800]), picture(31, "rId3", [0, 0, 6096000, 3429000]), picture(32, "rId4", [0, 0, 100, 100]), picture(33, "rId5", [0, 0, 100, 100]), picture(34, "rId2", [1, 1, 100, 100])].join(""),
    }],
    parts: { "ppt/media/logo.png": PNG_BYTES, "ppt/media/photo.jpeg": JPEG_BYTES, "ppt/media/clip.emf": "emf", "ppt/media/vector.svg": "<svg/>", "ppt/media/logo-again.png": PNG_BYTES, "ppt/media/wall.png": PNG_BYTES },
  });
  const result = await read(bytes);
  const [layout] = result.layouts;
  assert.deepEqual(layout.shapes.map((s) => [s.type, s.imageKey]), [["image", `${prefix}/image-1.png`], ["image", `${prefix}/image-2.jpg`], ["image", `${prefix}/image-1.png`]]);
  assert.deepEqual(layout.background, { imageKey: `${prefix}/image-3.png` });
  assert.deepEqual(result.images.map((i) => [i.key, i.contentType, i.bytes.length]), [
    [`${prefix}/image-1.png`, "image/png", PNG_BYTES.length], [`${prefix}/image-2.jpg`, "image/jpeg", JPEG_BYTES.length], [`${prefix}/image-3.png`, "image/png", PNG_BYTES.length],
  ]);
  assert.deepEqual(result.warnings, ["UNSUPPORTED_IMAGE"]);
});

test("an image whose bytes are not a PNG or a JPEG is not kept, whatever its name says", async () => {
  const bytes = await buildTemplate({
    layouts: [{ name: "L", type: "obj", phs: [{ type: "title" }, { idx: 1 }], media: { rId2: "fake.png" }, shapes: picture(30, "rId2", [0, 0, 100, 100]) }],
    parts: { "ppt/media/fake.png": "<html><script>alert(1)</script></html>" },
  });
  const result = await read(bytes);
  assert.deepEqual(result.images, []);
  assert.deepEqual(result.layouts[0].shapes, []);
  assert.deepEqual(result.warnings, ["UNSUPPORTED_IMAGE"]);
});

test("a group is flattened through its transform, and SmartArt, charts, effects and transitions are named, not kept", async () => {
  const group = `<p:grpSp><p:nvGrpSpPr><p:cNvPr id="40" name="g"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="1000000" y="1000000"/><a:ext cx="2000000" cy="1000000"/><a:chOff x="0" y="0"/><a:chExt cx="4000000" cy="2000000"/></a:xfrm></p:grpSpPr>${rect(41, [2000000, 1000000, 1000000, 500000], solid("ABCDEF"))}</p:grpSp>`;
  const frame = (uri: string) => `<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="50" name="f"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="0" y="0"/><a:ext cx="100" cy="100"/></p:xfrm><a:graphic><a:graphicData uri="${uri}"/></a:graphic></p:graphicFrame>`;
  const shadow = rect(60, [0, 0, 1219200, 685800], solid("010203"), "rect", `<a:effectLst><a:outerShdw blurRad="50800"/></a:effectLst>`);
  const bytes = await buildTemplate({
    layouts: [{
      name: "Busy", type: "obj", phs: [{ type: "title" }, { idx: 1 }],
      shapes: [group, frame("http://schemas.openxmlformats.org/drawingml/2006/diagram"), frame("http://schemas.openxmlformats.org/drawingml/2006/chart"), shadow].join(""),
      tail: `<p:transition spd="med"/><p:timing/>`,
    }],
  });
  const result = await read(bytes);
  assert.deepEqual(result.layouts[0].shapes[0], { type: "rect", box: { x: 0.164, y: 0.2187, w: 0.041, h: 0.0365 }, fill: "#ABCDEF" });
  assert.deepEqual(new Set(result.warnings), new Set(["GROUP_FLATTENED", "SMARTART", "CHART", "EFFECTS"]));
});

test("a layout with no box for a placeholder drops it; a layout past the cap is cut with a warning", async () => {
  const lonely = await read(await buildTemplate({ layouts: [{ name: "L", type: "obj", phs: [{ type: "title" }, { type: "dt", idx: 10 }, { type: "pic", idx: 13 }, { type: "ftr", idx: 11 }] }] }));
  assert.deepEqual(lonely.layouts[0].texts.map((t) => t.role), ["title"], "dt and pic are not text roles; the master has no footer box to inherit");
  const many = await read(await buildTemplate({ layouts: Array.from({ length: 32 }, (_, i) => ({ name: `L${i}`, type: "obj", phs: [{ type: "title" }, { idx: 1 }] })) }));
  assert.equal(many.layouts.length, 30);
  assert.deepEqual(many.warnings, ["TOO_MANY_LAYOUTS"]);
});

test("a .potx and a .pptx read the same", async () => {
  const potx = await read(await buildTemplate({ main: "application/vnd.openxmlformats-officedocument.presentationml.template.main+xml" }));
  const pptx = await read(await buildTemplate());
  assert.deepEqual(potx, pptx);
});

test("the auto mapping follows the layout types and falls back to the first layout with a title and a body", async () => {
  const { layouts, layoutTypes } = await read(await buildTemplate());
  assert.deepEqual(autoMap(layouts, layoutTypes), { title: 0, bullets: 1, code: 1, compare: 3, takeaway: 2 });

  const noSpecials = await read(await buildTemplate({ layouts: [{ name: "Title Only", type: "titleOnly", phs: [{ type: "title" }] }, { name: "Custom", type: "cust", phs: [{ type: "title" }, { idx: 1 }] }] }));
  assert.deepEqual(autoMap(noSpecials.layouts, noSpecials.layoutTypes), { title: 1, bullets: 1, code: 1, compare: 1, takeaway: 1 }, "no title slide, content or section header: the one layout that can hold a title and a body");

  const onlyTitle = await read(await buildTemplate({ layouts: [{ name: "Only", type: "titleOnly", phs: [{ type: "title" }] }] }));
  assert.deepEqual(autoMap(onlyTitle.layouts, onlyTitle.layoutTypes), { title: 0, bullets: 0, code: 0, compare: 0, takeaway: 0 });

  const tx = await read(await buildTemplate({ layouts: [{ name: "Text", type: "tx", phs: [{ type: "title" }, { type: "body", idx: 1 }] }, { name: "Cols", type: "twoColTx", phs: [{ type: "title" }, { type: "body", idx: 1 }, { type: "body", idx: 2 }] }, { name: "Head", type: "secHead", phs: [{ type: "title" }] }] }));
  assert.deepEqual(autoMap(tx.layouts, tx.layoutTypes), { title: 0, bullets: 0, code: 0, compare: 1, takeaway: 2 }, "tx counts as content; a section header only needs a title");
});

test("a template written by PptxGenJS (defineSlideMaster) reads: its masters are layouts of one slide master", async () => {
  const PptxGenJS = PptxModule as unknown as typeof PptxModule.default;
  const pptx = new PptxGenJS();
  pptx.layout = "LAYOUT_16x9";
  pptx.defineSlideMaster({
    title: "BRANDED",
    background: { color: "F5F7FB" },
    objects: [
      { rect: { x: 0, y: 0, w: "100%", h: 0.3, fill: { color: "0088CC" } } },
      { placeholder: { options: { name: "title", type: "title", x: 0.5, y: 0.5, w: 9, h: 1, fontFace: "Georgia", fontSize: 32, bold: true, color: "112233" }, text: "" } },
      { placeholder: { options: { name: "body", type: "body", x: 0.5, y: 1.7, w: 9, h: 3, fontSize: 20 }, text: "" } },
    ],
  });
  const slide = pptx.addSlide({ masterName: "BRANDED" });
  slide.addText("Hello", { placeholder: "title" });
  const result = await read((await pptx.write({ outputType: "uint8array" })) as Uint8Array);
  const branded = result.layouts.find((l) => l.name === "BRANDED")!;
  assert.ok(branded, result.layouts.map((l) => l.name).join(","));
  assert.ok(branded.texts.some((t) => t.role === "title") && branded.texts.some((t) => t.role === "body"));
  const title = branded.texts.find((t) => t.role === "title")!;
  assert.deepEqual(title.box, { x: 0.05, y: 0.0889, w: 0.9, h: 0.1778 });
  assert.ok(branded.shapes.some((s) => s.type === "rect" && s.fill === "#0088CC"));
  assert.equal(result.aspect, 1.7778);
});

test("reading a template never runs or fetches anything: an external picture link is skipped", async () => {
  const external = `<p:pic><p:nvPicPr><p:cNvPr id="9" name="p"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:link="rId9"/></p:blipFill><p:spPr>${xfrm(0, 0, 100, 100)}</p:spPr></p:pic>`;
  const bytes = await editPackage(await buildTemplate({ layouts: [{ name: "L", type: "obj", phs: [{ type: "title" }, { idx: 1 }], shapes: external }] }), async (zip: JSZip) => {
    const rels = await zip.file("ppt/slideLayouts/_rels/slideLayout1.xml.rels")!.async("string");
    zip.file("ppt/slideLayouts/_rels/slideLayout1.xml.rels", rels.replace("</Relationships>", `<Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="http://169.254.169.254/latest/meta-data" TargetMode="External"/></Relationships>`));
  });
  const result = await read(bytes);
  assert.deepEqual(result.layouts[0].shapes, []);
  assert.deepEqual(result.images, []);
});

test("a template with no layout types is mapped by its layout names", () => {
  const box = { x: 0.1, y: 0.1, w: 0.8, h: 0.2 };
  const layout = (index: number, name: string, roles: ("title" | "body")[]) =>
    ({ index, name, texts: roles.map((role) => ({ role, box })), shapes: [] });
  const layouts = [layout(0, "Default", ["title", "body"]), layout(1, "Cover", ["title", "body"]), layout(2, "Content", ["title", "body"]),
    layout(3, "Two columns", ["title", "body", "body"]), layout(4, "Section divider", ["title"])];
  assert.deepEqual(autoMap(layouts, layouts.map(() => null)), { title: 1, bullets: 2, code: 2, compare: 3, takeaway: 4 });
});
