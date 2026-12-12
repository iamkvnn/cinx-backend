import { cellBox, CODE_INK, decorBox, imageSize, color, FACES, H, isDark, MONO, pt, radius, turned, WHITE, half, mix, svgData, type Box, type Ctx, type DeckLogos, type Pptx, type Slide, type TextOptions } from "./pptx-base.js";
import { checkSvg, iconSvg, illustrationSvg, patternSvg, shapeSvg, type LayoutData } from "../style/layout-data.js";
import { partsOf, takes } from "../style/components.js";
import { chromeDark, drawFrame, drawPaper } from "./pptx-parts.js";
import { resolveScene } from "../style/layout-resolve.js";
import type { Illustration, LayoutDecor, LayoutItems, LayoutRegion, LayoutVariant, LessonScene, LessonStyle, PaletteKey, SceneColumn, Surface } from "../types.js";

type Runs = Exclude<Parameters<Slide["addText"]>[0], string>;

/** A row of text fits no more than this much of the glyphs' em on average; the estimate only decides how far to shrink, PowerPoint does the rest. */
const TEXT_EM = 0.55;
const CODE_EM = 0.6;
const MARKER_ICON = 0.045;
const MARKER_DOT = 0.014;
const RULE = 0.008;
const GRID_TILE_MAX = 0.34;
/** A bold glyph is about this wide per em, per character: only decides how far the type shrinks to fit its box width. */
const GLYPH_EM = 0.62;

export type { DeckLogos } from "./pptx-base.js";

const textAlign = (a: LayoutRegion["align"]) => (a === "center" ? "center" : a === "end" ? "right" : "left");
const textValign = (a: LayoutRegion["valign"]) => (a === "center" ? "middle" : a === "end" ? "bottom" : "top");
/** pptxgenjs reads a text box's inset as [left, right, bottom, top], in points. */
const inset = (l: number, t: number, r: number, b: number): [number, number, number, number] => [pt(l / H), pt(r / H), pt(b / H), pt(t / H)];

/** How many rows `text` takes in a box `width` inches wide, by the average glyph width: an estimate, not a measurement (BR-AIS-23). */
const rowsOf = (text: string, sizePt: number, width: number, em: number) => {
  const perRow = Math.max(1, Math.floor((width / ((sizePt * em) / 72)) * 0.92));
  return text.split("\n").reduce((n, p) => n + Math.max(1, Math.ceil(p.length / perRow)), 0);
};
const heightOf = (paragraphs: string[], sizePt: number, width: number, lineHeight: number, em: number) => (paragraphs.reduce((n, p) => n + rowsOf(p, sizePt, width, em), 0) * sizePt * lineHeight) / 72;

/** The largest scale from 1 down to `minScale` at which `fits` holds, else `minScale`: text shrinks to the minimum size, never below. */
function scaleToFit(minScale: number, fits: (scale: number) => boolean): number {
  for (let s = 1; s > minScale; s = Math.round((s - 0.05) * 100) / 100) if (fits(s)) return s;
  return minScale;
}

/** The fill and outline of a surface: palette roles only (BR-AIS-22). A card is in the course's card style (components.json › card). */
function surfacePaint(ctx: Ctx, surface: Surface, onDarkPage: boolean): { fill?: string; line?: { color: string; width: number } } {
  switch (surface) {
    case "card": return cardLook(ctx, onDarkPage).paint;
    case "tint": return { fill: color(ctx, "soft") };
    case "outline": return { line: { color: onDarkPage ? WHITE : color(ctx, "brand"), width: 1.25 } };
    case "brand": return { fill: color(ctx, "brand") };
    case "deep": return { fill: color(ctx, "deep") };
    case "accent": return { fill: color(ctx, "accent") };
    default: return {};
  }
}

interface CardLook {
  paint: { fill?: string; line?: { color: string; width: number } };
  /** Square corners (flat and tab), or a fixed radius in inches (offset); otherwise the style's corner. */
  square?: boolean;
  radius?: number;
  /** A hard shadow: a second shape behind, moved right and down. */
  offset?: { d: number; color: string };
  /** A thick strip along the top edge. */
  strip?: { h: number; color: string };
}

/** What a card is in the course's card style (components.json › card); on a dark page an outline card keeps its fill so its ink text stays readable. */
function cardLook(ctx: Ctx, onDarkPage: boolean): CardLook {
  const n = ctx.library?.card.numbers;
  const surface = color(ctx, "surface");
  const thin = n ? n.border * H * 72 : 0.75;
  switch (n ? ctx.parts.card : "soft") {
    case "flat": return { paint: { fill: surface }, square: true };
    case "outline": return { paint: { ...(onDarkPage ? { fill: surface } : {}), line: { color: color(ctx, "ink"), width: thin } } };
    case "offset": return { paint: { fill: surface, line: { color: color(ctx, "ink"), width: n!.firm * H * 72 } }, radius: 0.04 * ctx.style.corner, offset: { d: n!.offset * H, color: onDarkPage ? color(ctx, "accent") : color(ctx, "ink") } };
    // cinx-web rounds the corners of a tab card; here the strip is a straight bar, so the corners are square
    case "tab": return { paint: { fill: surface, line: { color: color(ctx, "line"), width: thin } }, square: true, strip: { h: n!.strip * H, color: color(ctx, "brand") } };
    default: return { paint: { fill: surface, line: { color: color(ctx, "line"), width: 0.75 } } };
  }
}

/** A surface's geometry: its fill and outline, its corner radius, and what is drawn before it (a hard shadow) and after it (a strip). */
function surfaceFace(ctx: Ctx, box: Box, surface: Surface, onDarkPage: boolean) {
  const paint = surfacePaint(ctx, surface, onDarkPage);
  const look = surface === "card" ? cardLook(ctx, onDarkPage) : null;
  const r = look?.square ? 0 : look?.radius !== undefined ? Math.min(look.radius, Math.min(box.w, box.h) / 2) : radius(ctx, box);
  const none = { type: "none" } as const;
  return {
    paint, r,
    before: () => {
      if (look?.offset) ctx.slide.addShape(r > 0.01 ? "roundRect" : "rect", { x: box.x + look.offset.d, y: box.y + look.offset.d, w: box.w, h: box.h, ...(r > 0.01 ? { rectRadius: r } : {}), fill: { color: look.offset.color }, line: none });
    },
    after: () => {
      if (look?.strip) ctx.slide.addShape("rect", { x: box.x, y: box.y, w: box.w, h: look.strip.h, fill: { color: look.strip.color }, line: none });
    },
  };
}

const LARGE_STEPS = new Set(["display", "h1", "h2"]);

/**
 * The text colour that follows from what is behind the text (style-spec.schema.json › $defs.surface); `tone` only
 * matters on a light ground, and brand only at a large step: brand on a light page is checked at 3:1, enough for large text only.
 */
function inkOn(ctx: Ctx, surface: Surface, tone: LayoutRegion["tone"], step?: string): string {
  if (surface === "brand" || surface === "deep") return WHITE;
  if (surface === "accent") return color(ctx, "accentInk");
  if (surface === "none" && ctx.pageDark) return WHITE;
  if (tone === "brand" && step && LARGE_STEPS.has(step)) return color(ctx, "brand");
  return color(ctx, tone === "muted" ? "muted" : "ink");
}

/** The colour of a marker or a column title on a surface: the brand colour on a light ground, the text colour on a dark one. */
const markOn = (ctx: Ctx, surface: Surface) => (isDark(surface, ctx.pageDark) || surface === "accent" ? inkOn(ctx, surface, "default") : color(ctx, "brand"));

/** A filled or outlined rounded rectangle for a surface (with its hard shadow or strip, for a card style that has one); nothing for `none`. */
function panel(ctx: Ctx, box: Box, surface: Surface, onDarkPage: boolean) {
  const face = surfaceFace(ctx, box, surface, onDarkPage);
  if (!face.paint.fill && !face.paint.line) return;
  face.before();
  ctx.slide.addShape(face.r > 0.01 ? "roundRect" : "rect", { ...box, ...(face.r > 0.01 ? { rectRadius: face.r } : {}), fill: face.paint.fill ? { color: face.paint.fill } : { type: "none" }, line: face.paint.line ?? { type: "none" } });
  face.after();
}

/** An icon from the packs, as an SVG image in `colour`; an id that is not in a pack, or icons switched off, draws nothing and says so. */
function drawIcon(ctx: Ctx, id: string | null | undefined, box: Box, colour: string): boolean {
  const art = ctx.iconsOn && id ? ctx.data.icons.get(id) : undefined;
  if (!art) return false;
  const data = `image/svg+xml;base64,${Buffer.from(iconSvg(art, colour)).toString("base64")}`;
  ctx.slide.addImage({ data, ...box, altText: id ?? "icon" });
  return true;
}

// ---------------------------------------------------------------- regions

/** The scene's heading, the title's subtitle, a code scene's notice, a pull quote or the label: one text box on the region's cells, with its surface behind it. */
function drawText(ctx: Ctx, region: LayoutRegion, text: string, role: "heading" | "subtitle" | "notice" | "quote" | "label") {
  if (!text) return;
  const { metrics } = ctx;
  const step = metrics.steps[region.step ?? metrics.defaultStep[role]];
  const surface = region.surface ?? "none";
  const pad = (metrics.itemPadding[surface] ?? 0) * H;
  const box = cellBox(metrics, ctx.grid, region.at);
  const base = pt(step.size);
  const scale = scaleToFit(metrics.minScale, (s) => heightOf([text], base * s, box.w - 2 * pad, step.lineHeight, TEXT_EM) <= box.h - 2 * pad);
  const face = surfaceFace(ctx, box, surface, ctx.pageDark);
  const { paint, r } = face;
  const filled = Boolean(paint.fill || paint.line);
  if (filled) face.before();
  ctx.slide.addText(text, {
    ...box, fontFace: ctx.face, fontSize: half(base * scale), bold: step.weight >= 700, color: inkOn(ctx, surface, region.tone, region.step ?? metrics.defaultStep[role]),
    align: textAlign(region.align), valign: textValign(region.valign), margin: inset(pad, pad, pad, pad), fit: "shrink", lang: ctx.lang, ...turned(region.rotate),
    ...(filled ? { shape: r > 0.01 ? "roundRect" : "rect", ...(r > 0.01 ? { rectRadius: r } : {}), fill: paint.fill ? { color: paint.fill } : { type: "none" }, line: paint.line ?? { type: "none" } } : {}),
  } as TextOptions);
  if (filled) face.after();
}

/**
 * The scene's heading in the course's heading style (components.json › heading): a rule under it, a bar before it, a kicker with the scene number
 * above it or a numbered badge before it. The style takes its room from the region (`takes`), the text shrinks into what is left, and the extra
 * shape sits against the text's estimated extent, placed by the region's alignment as cinx-web does. A turned region keeps the plain heading.
 */
function drawHeading(ctx: Ctx, region: LayoutRegion, text: string) {
  const library = ctx.library;
  const style = library && !region.rotate ? ctx.parts.heading : "plain";
  if (!text || !library || style === "plain") return drawText(ctx, region, text, "heading");
  const { metrics } = ctx;
  const n = library.heading.numbers;
  const room = takes(library, "heading", style);
  const step = metrics.steps[region.step ?? metrics.defaultStep.heading];
  const surface = region.surface ?? "none";
  const box = cellBox(metrics, ctx.grid, region.at);
  const pad = (metrics.itemPadding[surface] ?? 0) * H;
  panel(ctx, box, surface, ctx.pageDark);
  const area: Box = { x: box.x + pad, y: box.y + pad, w: box.w - 2 * pad, h: box.h - 2 * pad };
  const takeLeft = (room.left ?? 0) * H;
  const takeTop = (room.top ?? 0) * H;
  const takeBottom = (room.bottom ?? 0) * H;
  const textW = area.w - takeLeft;
  const base = pt(step.size);
  const scale = scaleToFit(metrics.minScale, (s) => heightOf([text], base * s, textW, step.lineHeight, TEXT_EM) <= area.h - takeTop - takeBottom);
  const size = half(base * scale);
  const textH = Math.min(area.h - takeTop - takeBottom, Math.max(heightOf([text], size, textW, step.lineHeight, TEXT_EM), (size * step.lineHeight) / 72));
  const block = takeTop + textH + takeBottom;
  const free = Math.max(0, area.h - block);
  const y0 = area.y + (region.valign === "center" ? free / 2 : region.valign === "end" ? free : 0);
  // one row of text is as wide as its characters; more than one fills the width
  const single = heightOf([text], size, textW, step.lineHeight, TEXT_EM) <= (size * step.lineHeight * 1.01) / 72;
  const estW = single ? Math.min(textW, (text.length * size * TEXT_EM) / 72) : textW;
  const placed = (width: number) => (region.align === "center" ? area.x + (area.w - width) / 2 : region.align === "end" ? area.x + area.w - width : area.x);
  const markColour = isDark(surface, ctx.pageDark) ? WHITE : color(ctx, "brand");
  const accent = color(ctx, "accent");
  const none = { type: "none" } as const;
  const number = String(ctx.number).padStart(2, "0");
  // a bar or a badge sits before the text, so the two are placed as one group
  const beside = takeLeft > 0;
  const groupW = beside ? takeLeft + Math.min(textW, estW * 1.12) : area.w;
  const gx = beside ? placed(groupW) : area.x;
  const ink = inkOn(ctx, surface, region.tone, region.step ?? metrics.defaultStep.heading);
  ctx.slide.addText(text, {
    x: beside ? gx + takeLeft : area.x, y: y0 + takeTop, w: beside ? groupW - takeLeft : area.w, h: textH, fontFace: ctx.face, fontSize: size, bold: step.weight >= 700, color: ink,
    align: beside ? "left" : textAlign(region.align), valign: "top", margin: 0, fit: "shrink", lang: ctx.lang,
  } as TextOptions);
  switch (style) {
    case "underline": {
      const width = n.rule.width * H;
      ctx.slide.addShape("rect", { x: placed(width), y: y0 + takeTop + textH + n.rule.gap * H, w: width, h: n.rule.height * H, fill: { color: accent }, line: none });
      break;
    }
    case "bar":
      ctx.slide.addShape("rect", { x: gx, y: y0 + takeTop, w: n.bar.width * H, h: textH, fill: { color: markColour }, line: none });
      break;
    case "kicker": {
      const dash = 0.22;
      const gap = 0.08;
      const sizePt = Math.round(n.kicker.size * H * 72 * 2) / 2;
      const numberW = (number.length * sizePt * (0.6 + 0.18)) / 72;
      const rowW = dash + gap + numberW;
      const x = placed(rowW);
      const cy = y0 + (n.kicker.size * H * 1.3) / 2;
      ctx.slide.addShape("rect", { x, y: cy - 0.008, w: dash, h: 0.016, fill: { color: accent }, line: none });
      ctx.slide.addText(number, {
        x: x + dash + gap, y: cy - 0.1, w: numberW * 1.2, h: 0.2, fontFace: MONO, fontSize: sizePt, bold: true, charSpacing: sizePt * 0.18, color: markColour, align: "left", valign: "middle", margin: 0, wrap: false, fit: "none", lang: ctx.lang,
      } as TextOptions);
      break;
    }
    case "number": {
      const side = n.badge.size * H;
      const dark = isDark(surface, ctx.pageDark);
      ctx.slide.addText(number, {
        x: gx, y: y0, w: side, h: side, shape: "roundRect", rectRadius: 0.05 * ctx.style.corner, fill: { color: dark ? WHITE : color(ctx, "brand") }, line: none, fontFace: MONO,
        fontSize: Math.round(side * 0.45 * 72 * 2) / 2, bold: true, color: dark ? color(ctx, "brand") : WHITE, align: "center", valign: "middle", margin: 0, wrap: false, fit: "none", lang: ctx.lang,
      } as TextOptions);
      break;
    }
  }
}

const KEYWORDS = /^(SELECT|FROM|WHERE|ORDER|BY|DESC|ASC|AND|OR|NOT|IN|LIKE|BETWEEN|JOIN|LEFT|RIGHT|INNER|ON|GROUP|HAVING|LIMIT|AS|INSERT|INTO|VALUES|UPDATE|SET|DELETE|CREATE|TABLE|def|return|if|else|elif|for|while|in|import|from|class|const|let|var|function|async|await|true|false|null|None|True|False)$/;

/** Printed code on paper, coloured as cinx-web does: keywords in the brand colour and bold, strings muted, numbers in the brand colour, the rest in ink. It reads; it does not parse. */
function paperRuns(ctx: Ctx, code: string): Runs {
  const ink = color(ctx, "ink");
  const brand = color(ctx, "brand");
  const muted = color(ctx, "muted");
  const runs: Runs = [];
  code.split("\n").forEach((line, row, all) => {
    const parts = line.split(/('[^']*'?|"[^"]*"?|\b\d+(?:\.\d+)?\b|\b[A-Za-z_]\w*\b)/).filter(Boolean);
    if (parts.length === 0) parts.push(" ");
    parts.forEach((part, i) => {
      const keyword = KEYWORDS.test(part);
      const tint = /^['"]/.test(part) ? muted : /^\d/.test(part) || keyword ? brand : ink;
      runs.push({ text: part, options: { color: tint, bold: keyword, ...(i === parts.length - 1 && row < all.length - 1 ? { breakLine: true } : {}) } });
    });
  });
  return runs;
}

/**
 * The code in the course's code style (components.json › code), in a monospace face; the lines are sized so the longest line and all rows fit
 * in what the style leaves of the region (its `takes`), down to the minimum. A turned region keeps the plain card: the bar, dots, gutter and rule are not turned with it.
 */
function drawCode(ctx: Ctx, region: LayoutRegion, source: string) {
  const { metrics, library } = ctx;
  // a string that ends in a newline is not split into paragraphs by PptxGenJS, so the lines would stay one run
  const code = source.replace(/\n+$/, "");
  const style = region.rotate ? "card" : ctx.parts.code;
  const n = library?.code.numbers;
  const room = takes(library, "code", style);
  const step = metrics.steps[region.step ?? metrics.defaultStep.code];
  const box = cellBox(metrics, ctx.grid, region.at);
  const pad = 0.03 * H;
  const left = pad + (room.left ?? 0) * H;
  const top = pad + (room.top ?? 0) * H;
  const rows = code.split("\n");
  const base = pt(step.size);
  const scale = scaleToFit(metrics.minScale, (s) => heightOf(rows, base * s, box.w - left - pad, metrics.codeLineHeight, CODE_EM) <= box.h - top - pad);
  const size = half(base * scale);
  const paper = style === "paper";
  const square = style === "slab" || paper;
  const r = square ? 0 : style === "terminal" ? Math.min(0.12 * ctx.style.corner, Math.min(box.w, box.h) / 2) : style === "numbered" ? Math.min(0.08 * ctx.style.corner, Math.min(box.w, box.h) / 2) : radius(ctx, box);
  const none = { type: "none" } as const;
  const valign = textValign(region.valign);
  const common = { fontFace: MONO, fontSize: size, lineSpacingMultiple: metrics.codeLineHeight, align: "left", valign, fit: "shrink", lang: "en-US" } as const;
  const codeBg = color(ctx, "codeBg");
  ctx.slide.addText(paper ? paperRuns(ctx, code) : code, {
    ...box, ...common, color: paper ? color(ctx, "ink") : CODE_INK, margin: inset(left, top, pad, pad), ...turned(region.rotate),
    ...(paper ? {} : { shape: r > 0.01 ? "roundRect" : "rect", ...(r > 0.01 ? { rectRadius: r } : {}), fill: { color: codeBg }, line: none }),
  } as TextOptions);
  if (!n) return;
  if (style === "terminal") {
    const bar = n.bar * H;
    ctx.slide.addShape("round2SameRect", { x: box.x, y: box.y, w: box.w, h: bar, rectRadius: r, fill: { color: mix(WHITE, codeBg, 0.07) }, line: none } as never);
    const d = n.dot * H;
    [color(ctx, "accent"), color(ctx, "keyword"), color(ctx, "string")].forEach((fill, i) => ctx.slide.addShape("ellipse", { x: box.x + 0.16 + i * (d + 0.07), y: box.y + (bar - d) / 2, w: d, h: d, fill: { color: fill }, line: none }));
  } else if (style === "slab") {
    ctx.slide.addShape("rect", { x: box.x, y: box.y, w: n.rule * H, h: box.h, fill: { color: color(ctx, "accent") }, line: none });
  } else if (style === "numbered" || paper) {
    // the numbers share the code's size, spacing and anchor, so each sits beside its own line
    const numbers = rows.map((_, i) => String(i + 1)).join("\n");
    ctx.slide.addText(numbers, {
      x: box.x, y: box.y, w: left - 0.1, h: box.h, ...common, align: "right", margin: inset(0, top, 0, pad),
      color: paper ? color(ctx, "muted") : WHITE, ...(paper ? {} : { transparency: 62 }),
    } as TextOptions);
  }
}

/** The brand mark: the style's logo for the ground it sits on, else the style's name in the brand colour. */
function drawLogo(ctx: Ctx, region: LayoutRegion) {
  const surface = region.surface ?? "none";
  const dark = isDark(surface, ctx.pageDark);
  const bytes = dark ? ctx.logos.dark ?? ctx.logos.light : ctx.logos.light;
  const box = cellBox(ctx.metrics, ctx.grid, region.at);
  const size = bytes ? imageSize(bytes) : null;
  if (bytes && size && size.w > 0 && size.h > 0) {
    const scale = Math.min(box.w / size.w, box.h / size.h);
    const w = size.w * scale;
    const h = size.h * scale;
    const x = box.x + (region.align === "center" ? (box.w - w) / 2 : region.align === "end" ? box.w - w : 0);
    const y = box.y + (region.valign === "center" ? (box.h - h) / 2 : region.valign === "end" ? box.h - h : 0);
    const mime = bytes[0] === 0x89 ? "image/png" : "image/jpeg";
    ctx.slide.addImage({ data: `${mime};base64,${Buffer.from(bytes).toString("base64")}`, x, y, w, h, altText: ctx.style.name, ...turned(region.rotate) });
    return;
  }
  const step = ctx.metrics.steps[region.step ?? "body"];
  ctx.slide.addText(ctx.style.name, {
    ...box, fontFace: ctx.face, fontSize: half(pt(step.size)), bold: true, color: dark ? WHITE : color(ctx, "brand"), align: textAlign(region.align), valign: textValign(region.valign),
    margin: 0, fit: "shrink", lang: ctx.lang, ...turned(region.rotate),
  } as TextOptions);
}

interface Item {
  text: string;
  icon?: string | null;
}

/** Where `count` items go in a flow of `cols` columns inside `inner`: each cell's rectangle, given the height of each row. */
function gridCells(inner: Box, cols: number, gap: number, rowHeights: number[], valign: LayoutRegion["valign"], count: number): Box[] {
  const w = (inner.w - (cols - 1) * gap) / cols;
  const total = rowHeights.reduce((a, b) => a + b, 0) + (rowHeights.length - 1) * gap;
  const free = Math.max(0, inner.h - total);
  let y = inner.y + (valign === "center" ? free / 2 : valign === "end" ? free : 0);
  const cells: Box[] = [];
  rowHeights.forEach((h) => {
    for (let c = 0; c < cols && cells.length < count; c++) cells.push({ x: inner.x + c * (w + gap), y, w, h });
    y += h + gap;
  });
  return cells;
}

/**
 * The lines of a scene as items: stacked or in a grid, each with its marker (number, dot or icon) and its surface. Items take the
 * height their text needs (a grid's share, at most), and text shrinks together until all of them fit.
 */
function drawLines(ctx: Ctx, region: LayoutRegion, items: Item[]) {
  if (items.length === 0) return;
  const { metrics } = ctx;
  const spec: LayoutItems = region.items ?? { flow: "stack" };
  const regionSurface = region.surface ?? "none";
  const itemSurface = spec.surface ?? "none";
  const effective: Surface = itemSurface !== "none" ? itemSurface : regionSurface;
  const marker = spec.marker ?? "none";
  const step = metrics.steps[region.step ?? metrics.defaultStep.lines];
  const box = cellBox(metrics, ctx.grid, region.at);
  const rpad = (metrics.itemPadding[regionSurface] ?? 0) * H;
  panel(ctx, box, regionSurface, ctx.pageDark);
  const inner: Box = { x: box.x + rpad, y: box.y + rpad, w: box.w - 2 * rpad, h: box.h - 2 * rpad };
  const gap = metrics.gap[spec.gap ?? "normal"] * H;
  const pad = (metrics.itemPadding[itemSurface] ?? 0) * H;
  const list = ctx.library ? ctx.parts.list : "plain";
  const n = ctx.library?.list.numbers;
  // the numerals style gives a number a wider slot, for the large light numeral
  const numerals = list === "numerals" && marker === "number" && n !== undefined;
  const markW = (numerals ? takes(ctx.library, "list", "numerals").marker ?? 0.08 : metrics.markerWidth[marker] ?? 0) * H;
  // the rows style rules a hairline under every point but the last, on a plain stack only
  const ruled = list === "rows" && n !== undefined && spec.flow !== "grid" && itemSurface === "none";
  const cols = spec.flow === "grid" ? Math.min(4, Math.max(1, spec.columns ?? 2)) : 1;
  const rows = Math.ceil(items.length / cols);
  const cellW = (inner.w - (cols - 1) * gap) / cols;
  const textW = cellW - 2 * pad - markW;
  const base = pt(step.size);
  const natural = (item: Item, s: number, at: number) =>
    Math.max(heightOf([item.text], base * s, textW, step.lineHeight, TEXT_EM), (base * s * step.lineHeight) / 72) + 2 * pad + (ruled && at < items.length - 1 ? gap : 0);
  const rowHeights = (s: number) => {
    const out: number[] = [];
    for (let r = 0; r < rows; r++) out.push(Math.max(...items.slice(r * cols, r * cols + cols).map((it, c) => natural(it, s, r * cols + c))));
    return out;
  };
  const cap = spec.flow === "grid" ? Math.min(GRID_TILE_MAX * H, (inner.h - (rows - 1) * gap) / rows) : Infinity;
  const scale = scaleToFit(metrics.minScale, (s) => {
    const heights = rowHeights(s);
    return spec.flow === "grid" ? Math.max(...heights) <= cap : heights.reduce((a, b) => a + b, 0) + (rows - 1) * gap <= inner.h;
  });
  const heights = rowHeights(scale);
  const tile = Math.max(...heights);
  const cells = gridCells(inner, cols, gap, spec.flow === "grid" ? heights.map(() => Math.min(tile, cap)) : heights, region.valign, items.length);

  const size = half(base * scale);
  const firstRow = (size * step.lineHeight) / 72;
  const mark = markOn(ctx, effective);
  const onDark = isDark(effective, ctx.pageDark);
  items.forEach((item, i) => {
    const cell = cells[i];
    panel(ctx, cell, itemSurface, isDark(regionSurface, ctx.pageDark));
    const top = cell.y + pad;
    const left = cell.x + pad;
    const centreY = top + firstRow / 2;
    const dash = list === "dash" && n !== undefined;
    if (marker === "number") {
      const big = numerals ? size * n.numeral : size;
      const h = numerals ? (big * 1.1) / 72 : firstRow;
      ctx.slide.addText(numerals ? String(i + 1).padStart(2, "0") : `${i + 1}${dash ? "/" : ""}`, {
        x: left, y: numerals ? centreY - h / 2 : top, w: markW, h, fontFace: numerals ? MONO : ctx.face, fontSize: half(big), bold: !numerals, color: mark, align: "left", valign: numerals ? "middle" : "top", margin: 0, ...(numerals ? { wrap: false } : {}), lang: ctx.lang,
      } as TextOptions);
    } else if (marker === "icon" && drawIcon(ctx, item.icon, { x: left, y: centreY - (MARKER_ICON * H) / 2, w: MARKER_ICON * H, h: MARKER_ICON * H }, mark)) {
      // drawn
    } else if (dash && (marker === "dot" || marker === "icon")) {
      const h = n.hairline * 2.4 * H;
      ctx.slide.addShape("rect", { x: left, y: centreY - h / 2, w: n.dash * H, h, fill: { color: onDark ? mark : color(ctx, "accent") }, line: { type: "none" } });
    } else if (list === "check" && n !== undefined && (marker === "dot" || marker === "icon")) {
      const side = n.check * H;
      ctx.slide.addImage({ data: svgData(checkSvg(mark)), x: left, y: centreY - side / 2, w: side, h: side, altText: "" });
    } else if (marker === "dot" || marker === "icon") {
      const d = MARKER_DOT * H;
      const slot = marker === "icon" ? MARKER_ICON * H : markW;
      ctx.slide.addShape("ellipse", { x: left + (slot - d) / 2, y: centreY - d / 2, w: d, h: d, fill: { color: mark }, line: { type: "none" } });
    }
    if (ruled && i < items.length - 1) {
      ctx.slide.addShape("rect", { x: cell.x, y: cell.y + cell.h - (n.hairline * H) / 2, w: cell.w, h: n.hairline * H, fill: onDark ? { color: WHITE, transparency: 65 } : { color: color(ctx, "line") }, line: { type: "none" } });
    }
    ctx.slide.addText(item.text, {
      x: left + markW, y: top, w: cell.w - 2 * pad - markW, h: Math.max(0.1, cell.h - 2 * pad), fontFace: ctx.face, fontSize: size, bold: step.weight >= 700, color: inkOn(ctx, effective, region.tone, region.step ?? metrics.defaultStep.lines),
      align: textAlign(region.align), valign: "top", margin: 0, fit: "shrink", lang: ctx.lang,
    } as TextOptions);
  });
}

/** The compare scene's columns as panels: a title (with its icon), then the items as bullets, inside the item surface. */
function drawColumns(ctx: Ctx, region: LayoutRegion, columns: SceneColumn[]) {
  if (columns.length === 0) return;
  const { metrics } = ctx;
  const spec: LayoutItems = region.items ?? { flow: "grid" };
  const regionSurface = region.surface ?? "none";
  const itemSurface = spec.surface ?? "none";
  const effective: Surface = itemSurface !== "none" ? itemSurface : regionSurface;
  const step = metrics.steps[region.step ?? metrics.defaultStep.columns];
  const box = cellBox(metrics, ctx.grid, region.at);
  const rpad = (metrics.itemPadding[regionSurface] ?? 0) * H;
  panel(ctx, box, regionSurface, ctx.pageDark);
  const inner: Box = { x: box.x + rpad, y: box.y + rpad, w: box.w - 2 * rpad, h: box.h - 2 * rpad };
  const gap = metrics.gap[spec.gap ?? "normal"] * H;
  const pad = Math.max(metrics.itemPadding[itemSurface] ?? 0, 0.01) * H;
  const perRow = spec.flow === "grid" ? Math.min(columns.length, Math.max(1, spec.columns ?? 2), 4) : 1;
  const rows = Math.ceil(columns.length / perRow);
  const cellW = (inner.w - (perRow - 1) * gap) / perRow;
  const slot = (inner.h - (rows - 1) * gap) / rows;
  const base = pt(step.size);
  const iconSide = MARKER_ICON * H;
  const marker = spec.marker ?? "dot";
  const ink = inkOn(ctx, effective, region.tone, region.step ?? metrics.defaultStep.columns);
  const hasIcon = (c: SceneColumn) => ctx.iconsOn && !!c.icon && ctx.data.icons.has(c.icon);
  const parts = (c: SceneColumn, s: number) => {
    const titleW = cellW - 2 * pad - (hasIcon(c) ? iconSide + 0.08 * H : 0);
    const titleH = c.title ? heightOf([c.title], base * 1.1 * s, titleW, step.lineHeight, TEXT_EM) + 0.012 * H : 0;
    const itemsH = heightOf((c.items ?? []).map((t) => `• ${t}`), base * s, cellW - 2 * pad, step.lineHeight, TEXT_EM) + (c.items?.length ?? 0) * 0.008 * H;
    return { titleW, titleH, itemsH };
  };
  const scale = scaleToFit(metrics.minScale, (s) => columns.every((c) => parts(c, s).titleH + parts(c, s).itemsH + 2 * pad <= slot));
  const naturalMax = Math.max(...columns.map((c) => parts(c, scale).titleH + parts(c, scale).itemsH + 2 * pad));
  const height = rows > 1 ? slot : Math.min(slot, Math.max(naturalMax, 0.6 * slot));
  const cells = gridCells(inner, perRow, gap, Array.from({ length: rows }, () => height), region.valign, columns.length);

  columns.forEach((column, i) => {
    const cell = cells[i];
    panel(ctx, cell, itemSurface, isDark(regionSurface, ctx.pageDark));
    const p = parts(column, scale);
    const left = cell.x + pad;
    const withIcon = hasIcon(column);
    if (withIcon) drawIcon(ctx, column.icon, { x: left, y: cell.y + pad + Math.max(0, (p.titleH - iconSide) / 2), w: iconSide, h: iconSide }, markOn(ctx, effective));
    if (column.title) {
      ctx.slide.addText(column.title, {
        x: left + (withIcon ? iconSide + 0.08 * H : 0), y: cell.y + pad, w: p.titleW, h: Math.max(0.1, p.titleH), fontFace: ctx.face, fontSize: half(base * 1.1 * scale), bold: true,
        color: markOn(ctx, effective), align: textAlign(region.align), valign: "top", margin: 0, fit: "shrink", lang: ctx.lang,
      } as TextOptions);
    }
    const items = column.items ?? [];
    if (items.length === 0) return;
    const runs: Runs = items.map((text) => ({
      text,
      options: { breakLine: true, fontSize: half(base * scale), paraSpaceAfter: 0.008 * H * 72, bullet: marker === "none" ? false : marker === "number" ? { type: "number" } : true },
    }));
    const top = cell.y + pad + p.titleH;
    ctx.slide.addText(runs, { x: left, y: top, w: cell.w - 2 * pad, h: Math.max(0.1, cell.y + cell.h - pad - top), fontFace: ctx.face, color: ink, align: "left", valign: "top", margin: 0, fit: "shrink", lang: ctx.lang } as TextOptions);
  });
}

/** A decor shape behind the regions: a rectangle, band, circle, rule, polygon or path, in a palette role at its opacity, optionally with a gradient and a turn. */
function drawDecor(ctx: Ctx, decor: LayoutDecor) {
  const box = decorBox(ctx.metrics, ctx.grid, decor);
  if (decor.shape === "glyph") return drawGlyph(ctx, decor, box);
  if (decor.shape === "motif") return drawMotif(ctx, decor, box);
  if (!decor.fill) return;
  if (decor.pattern) {
    // a pattern replaces the flat fill: one SVG picture in the shape's own geometry
    const r = decor.shape === "rect" ? radius(ctx, box) : 0;
    const svg = patternSvg(decor, ctx.style.palette, { w: box.w / H, h: box.h / H }, ctx.metrics.pattern, r > 0.01 ? { rx: r / box.w, ry: r / box.h } : undefined);
    ctx.slide.addImage({ data: `image/svg+xml;base64,${Buffer.from(svg).toString("base64")}`, ...box, altText: "", ...turned(decor.rotate) });
    return;
  }
  const fill = { color: color(ctx, decor.fill), transparency: Math.round((1 - (decor.opacity ?? 1)) * 100) };
  const none = { type: "none" } as const;
  const turn = turned(decor.rotate);
  // PowerPoint shapes have no gradient fill here and no polygon or path, so those are SVG pictures built from the shape's data
  const picture = decor.gradient || decor.shape === "polygon" || decor.shape === "path";
  const draw = (target: Box, plain: () => void, rounded?: { rx: number; ry: number }) => {
    if (!picture) return plain();
    const data = `image/svg+xml;base64,${Buffer.from(shapeSvg(decor, ctx.style.palette, rounded)).toString("base64")}`;
    ctx.slide.addImage({ data, ...target, altText: "", ...turn });
  };
  switch (decor.shape) {
    case "circle": {
      const d = Math.min(box.w, box.h);
      const square = { x: box.x + (box.w - d) / 2, y: box.y + (box.h - d) / 2, w: d, h: d };
      draw(square, () => ctx.slide.addShape("ellipse", { ...square, fill, line: none, ...turn }));
      break;
    }
    case "line": {
      const t = RULE * H;
      const rule: Box = box.w >= box.h ? { x: box.x, y: box.y + (box.h - t) / 2, w: box.w, h: t } : { x: box.x + (box.w - t) / 2, y: box.y, w: t, h: box.h };
      draw(rule, () => ctx.slide.addShape("rect", { ...rule, fill, line: none, ...turn }));
      break;
    }
    case "band":
      draw(box, () => ctx.slide.addShape("rect", { ...box, fill, line: none, ...turn }));
      break;
    case "polygon":
    case "path":
      draw(box, () => undefined);
      break;
    default: {
      const r = radius(ctx, box);
      draw(box, () => ctx.slide.addShape(r > 0.01 ? "roundRect" : "rect", { ...box, ...(r > 0.01 ? { rectRadius: r } : {}), fill, line: none, ...turn }), r > 0.01 ? { rx: r / box.w, ry: r / box.h } : undefined);
    }
  }
}

/** The scene's illustration as an SVG picture built from its node data in the style's colours, as large as its aspect lets it be in the region. */
function drawIllustration(ctx: Ctx, region: LayoutRegion, art: Illustration | null | undefined) {
  if (!art) return;
  const box = cellBox(ctx.metrics, ctx.grid, region.at);
  panel(ctx, box, region.surface ?? "none", ctx.pageDark);
  const aspect = art.aspect ?? 1;
  let w = box.w;
  let h = w / aspect;
  if (h > box.h) {
    h = box.h;
    w = h * aspect;
  }
  const x = box.x + (region.align === "start" ? 0 : region.align === "end" ? box.w - w : (box.w - w) / 2);
  const y = box.y + (region.valign === "start" ? 0 : region.valign === "end" ? box.h - h : (box.h - h) / 2);
  const data = `image/svg+xml;base64,${Buffer.from(illustrationSvg(art, ctx.style.palette)).toString("base64")}`;
  ctx.slide.addImage({ data, x, y, w, h, altText: art.idea ?? "illustration", ...turned(region.rotate) });
}

/** A box turned `degrees` clockwise around `centre`: where PowerPoint puts a shape that is turned with its region, not around itself. */
function turnedAbout(box: Box, centre: { x: number; y: number }, degrees: number): Box {
  const a = (degrees * Math.PI) / 180;
  const dx = box.x + box.w / 2 - centre.x;
  const dy = box.y + box.h / 2 - centre.y;
  return { x: centre.x + dx * Math.cos(a) - dy * Math.sin(a) - box.w / 2, y: centre.y + dx * Math.sin(a) + dy * Math.cos(a) - box.h / 2, w: box.w, h: box.h };
}

/** A region's focal mark in the accent role, above its surface: a frame, a frame with a handle, or an underline (layout-metrics.json › emphasis). */
/**
 * A region's emphasis in the accent role. A region with a surface is framed at its box; a bare text region (no surface)
 * around its text's estimated height, as cinx-web frames the content; code fills its box here, so its box is the block.
 */
function drawEmphasis(ctx: Ctx, region: LayoutRegion, text: string[] = []) {
  if (!region.emphasis) return;
  const e = ctx.metrics.emphasis;
  const box = hugged(ctx, region, cellBox(ctx.metrics, ctx.grid, region.at), text);
  const centre = { x: box.x + box.w / 2, y: box.y + box.h / 2 };
  const accent = color(ctx, "accent");
  const spin = (b: Box) => (region.rotate ? { ...turnedAbout(b, centre, region.rotate), ...turned(region.rotate) } : b);
  if (region.emphasis === "underline") {
    const bar: Box = { x: box.x, y: box.y + box.h + e.underline.gap * H, w: box.w * e.underline.width, h: e.underline.height * H };
    ctx.slide.addShape("rect", { ...spin(bar), fill: { color: accent }, line: { type: "none" } });
    return;
  }
  // the stroke is centred on the region's box grown by `outset`, as cinx-web draws it
  const stroke = e.stroke * H;
  const grow = e.outset * H;
  const frame: Box = { x: box.x - grow, y: box.y - grow, w: box.w + 2 * grow, h: box.h + 2 * grow };
  ctx.slide.addShape("rect", { ...spin(frame), fill: { type: "none" }, line: { color: accent, width: stroke * 72 } });
  if (region.emphasis === "selected") {
    const side = e.handle * H;
    ctx.slide.addShape("rect", { ...spin({ x: frame.x + frame.w - side / 2, y: frame.y + frame.h - side / 2, w: side, h: side }), fill: { color: accent }, line: { type: "none" } });
  }
}

function hugged(ctx: Ctx, region: LayoutRegion, box: Box, text: string[]): Box {
  const bare = (region.surface ?? "none") === "none" && (region.items?.surface ?? "none") === "none";
  if (!bare || region.role === "code" || !text.length) return box;
  const { metrics } = ctx;
  const step = metrics.steps[region.step ?? metrics.defaultStep[region.role] ?? "body"];
  const gaps = region.role === "lines" ? (text.length - 1) * (metrics.gap[region.items?.gap ?? "normal"] ?? 0) * H : 0;
  const h = Math.min(box.h, heightOf(text, pt(step.size), box.w, step.lineHeight, TEXT_EM) + gaps);
  const y = region.valign === "end" ? box.y + box.h - h : region.valign === "center" ? box.y + (box.h - h) / 2 : box.y;
  return { ...box, y, h };
}

/** decor `glyph`: the scene's number, the first word of its heading or a literal, as type filling the box (layout-metrics.json › glyph). */
function drawGlyph(ctx: Ctx, decor: LayoutDecor, box: Box) {
  const g = decor.glyph;
  const label = g?.source === "sceneNumber" ? String(ctx.number).padStart(2, "0") : g?.source === "headingWord" ? ctx.heading.trim().split(/\s+/)[0] ?? "" : g?.text ?? "";
  if (!label || !decor.fill) return;
  const { glyph } = ctx.metrics;
  const size = Math.min(box.h * 72 * glyph.fill, (box.w * 72) / (label.length * GLYPH_EM));
  ctx.slide.addText(label, {
    ...box, fontFace: ctx.face, fontSize: Math.max(1, Math.floor(size * 2) / 2), bold: glyph.weight >= 700, color: color(ctx, decor.fill), transparency: Math.round((1 - (decor.opacity ?? 1)) * 100),
    align: "center", valign: "middle", margin: 0, wrap: false, fit: "none", lang: ctx.lang, ...turned(decor.rotate),
  } as TextOptions);
}

/** decor `motif`: the course's motif as an SVG picture in its own roles, as large as its aspect lets it be in the box, centred; nothing when the style has none. */
function drawMotif(ctx: Ctx, decor: LayoutDecor, box: Box) {
  const art = ctx.style.artDirection?.motif;
  if (!art) return;
  const aspect = art.aspect ?? 1;
  let w = box.w;
  let h = w / aspect;
  if (h > box.h) {
    h = box.h;
    w = h * aspect;
  }
  const data = `image/svg+xml;base64,${Buffer.from(illustrationSvg(art, ctx.style.palette, decor.opacity ?? 1)).toString("base64")}`;
  ctx.slide.addImage({ data, x: box.x + (box.w - w) / 2, y: box.y + (box.h - h) / 2, w, h, altText: art.idea ?? "motif", ...turned(decor.rotate) });
}

// ---------------------------------------------------------------- scenes

const BACKGROUND: Record<NonNullable<LayoutVariant["background"]>, PaletteKey> = { bg: "bg", surface: "surface", soft: "soft", brand: "brand", deep: "deep" };

/** One slide for `scene` from what it resolves to (its page, else its set's variant), drawn as native shapes, text boxes and SVG pictures (BR-AIS-22). False, with nothing drawn, when the scene is drawn by family A. */
export function drawLayoutScene(pptx: Pptx, scene: LessonScene, style: LessonStyle, data: LayoutData, logos: DeckLogos, lang: string, index = 0, deck: { title: string; total: number } = { title: "", total: index + 1 }): boolean {
  const resolved = resolveScene(style, scene);
  if (!resolved) return false;
  const { variant, grid } = resolved;
  const background = variant.background ?? "bg";
  const slide = pptx.addSlide();
  const ctx: Ctx = {
    slide, pptx, style, metrics: data.metrics, grid, data, logos, lang, face: FACES[style.font], iconsOn: style.icons?.enabled !== false, pageDark: background === "brand" || background === "deep",
    library: data.components, parts: partsOf(style, data.components), number: index + 1, total: deck.total, lessonTitle: deck.title, heading: scene.heading,
  };
  slide.background = { color: color(ctx, BACKGROUND[background]) };
  // the backdrop sits on the plain page only, as in cinx-web; the paper is the one the deck draws (glow, dots and grid are not)
  if (style.backdrop === "paper" && background === "bg") drawPaper(ctx);
  for (const decor of variant.decor ?? []) drawDecor(ctx, decor);

  const lines = scene.lines ?? [];
  // a quote region takes the first line; a lines region of the same page shows the rest
  const quoted = variant.regions.some((r) => r.role === "quote") && lines.length > 0;
  const rest = quoted ? lines.slice(1) : lines;
  const layered = variant.regions.map((region, i) => ({ region, i })).sort((a, b) => (a.region.layer ?? 0) - (b.region.layer ?? 0) || a.i - b.i);
  for (const { region } of layered) {
    switch (region.role) {
      case "heading": drawHeading(ctx, region, scene.heading); break;
      case "subtitle": drawText(ctx, region, lines.join("\n"), "subtitle"); break;
      case "notice": drawText(ctx, region, lines.join(" "), "notice"); break;
      case "quote": drawText(ctx, region, lines[0] ?? "", "quote"); break;
      case "label": drawText(ctx, region, scene.label ?? "", "label"); break;
      case "code": drawCode(ctx, region, scene.code ?? ""); break;
      case "lines": drawLines(ctx, region, rest.map((text, i): Item => ({ text, icon: scene.icons?.[i + (quoted ? 1 : 0)] ?? null }))); break;
      case "columns": drawColumns(ctx, region, scene.columns?.length ? scene.columns.slice(0, 4) : lines.length ? [{ items: lines }] : []); break;
      case "logo": drawLogo(ctx, region); break;
      case "illustration": drawIllustration(ctx, region, scene.illustration); break;
    }
    const said: Record<string, string[]> = { heading: [scene.heading], subtitle: lines, notice: lines.length ? [lines.join(" ")] : [], quote: lines.slice(0, 1), lines: rest };
    // an empty notice draws nothing, so it gets no frame either
    if (!(region.role === "notice" && !lines.length)) drawEmphasis(ctx, region, said[region.role] ?? []);
  }
  drawFrame(ctx, chromeDark(ctx, variant));
  slide.addNotes(scene.narration);
  return true;
}
