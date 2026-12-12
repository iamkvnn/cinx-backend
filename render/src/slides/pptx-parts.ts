import { frameSpec, grainPng, type Corner, type FrameSpec } from "../style/components.js";
import type { LayoutVariant } from "../types.js";
import { color, decorBox, H, imageSize, isDarkColor, MONO, W, WHITE, type Ctx, type Slide, type TextOptions } from "./pptx-base.js";

type Runs = Exclude<Parameters<Slide["addText"]>[0], string>;

// ---------------------------------------------------------------- paper

let grain: { strength: number; data: string } | null = null;

/** The paper background (components.json › background): a fine grain over the whole page and a faint ruled margin in the accent colour down the left. */
export function drawPaper(ctx: Ctx) {
  const n = ctx.library?.background.numbers;
  if (!n) return;
  if (!grain || grain.strength !== n.grain) grain = { strength: n.grain, data: `image/png;base64,${Buffer.from(grainPng(n.grain)).toString("base64")}` };
  ctx.slide.addImage({ data: grain.data, x: 0, y: 0, w: W, h: H, altText: "" });
  // cinx-web draws the rule 0.12 container-width units wide, in the accent at 55%
  ctx.slide.addShape("rect", { x: n.margin * H, y: 0, w: 0.012, h: H, fill: { color: color(ctx, "accent"), transparency: 45 }, line: { type: "none" } });
}

// ---------------------------------------------------------------- frame

export type Spot = "tl" | "tr" | "bl" | "br" | "tm" | "bm";
export type ChromeDark = Record<Spot, boolean>;

/** The spots a frame style may put a piece on, in inches: the four corners and the middle of the top and bottom bands. */
const SPOTS: Record<Spot, [number, number]> = { tl: [1.2, 0.37], tr: [8.8, 0.37], bl: [1.2, H - 0.22], br: [9.2, H - 0.22], tm: [5, 0.15], bm: [5, H - 0.15] };
const DARK_ROLES = new Set<string>(["brand", "deep"]);

/** A shape that is dark all over: a brand or deep fill, fading only into another dark role; a line, a free path, a pattern, a glyph and a motif are not counted. */
const darkShape = (d: NonNullable<LayoutVariant["decor"]>[number]) =>
  d.fill !== undefined && DARK_ROLES.has(d.fill) && !d.pattern && (!d.gradient || DARK_ROLES.has(d.gradient.to)) && (d.opacity ?? 1) >= 0.6 && !["line", "path", "glyph", "motif"].includes(d.shape);

function inPolygon(x: number, y: number, box: { x: number; y: number; w: number; h: number }, points: string | undefined): boolean {
  if (!points || !/^[0-9. ,-]+$/.test(points)) return false;
  const corners = points.trim().split(/\s+/).map((pair) => pair.split(",").map(Number)).filter((pair) => pair.length === 2 && pair.every(Number.isFinite));
  const px = ((x - box.x) / box.w) * 100;
  const py = ((y - box.y) / box.h) * 100;
  let inside = false;
  for (let i = 0, j = corners.length - 1; i < corners.length; j = i++) {
    const [xi, yi] = corners[i];
    const [xj, yj] = corners[j];
    if (yi > py !== yj > py && px < ((xj - xi) * (py - yi)) / (yj - yi) + xi) inside = !inside;
  }
  return inside;
}

/** Which pieces of the page frame sit on something dark (a brand or deep page, or a mostly opaque brand or deep shape under them); those take white. Same rule as cinx-web's `chromeDark`. */
export function chromeDark(ctx: Ctx, variant: LayoutVariant): ChromeDark {
  const page = variant.background === "brand" || variant.background === "deep";
  const shapes = (variant.decor ?? []).filter(darkShape).map((decor) => ({ decor, box: decorBox(ctx.metrics, ctx.grid, decor) }));
  const out = {} as ChromeDark;
  for (const spot of Object.keys(SPOTS) as Spot[]) {
    const [x, y] = SPOTS[spot];
    out[spot] = page || shapes.some(({ decor, box }) => {
      if (decor.shape === "polygon") return inPolygon(x, y, box, decor.points);
      if (decor.shape !== "circle") return x >= box.x && x <= box.x + box.w && y >= box.y && y <= box.y + box.h;
      const r = Math.min(box.w, box.h) / 2;
      return (x - (box.x + box.w / 2)) ** 2 + (y - (box.y + box.h / 2)) ** 2 <= r * r;
    });
  }
  return out;
}

const two = (n: number) => String(n).padStart(2, "0");
/** What a row of text takes, by the average glyph width: only places the pieces beside each other, the text box does the rest. */
const widthOf = (text: string, sizePt: number, em: number) => (text.length * sizePt * em) / 72;

/** One thing in a corner of the frame: its size, and how to draw it with its left edge at `x` (or its right edge, when `right`) and its centre at `cy`. */
interface Piece {
  w: number;
  h: number;
  draw: (x: number, cy: number, right: boolean) => void;
}

/**
 * The page frame in the course's frame style (components.json › frame): brand mark, lesson title, progress and page number in the corners and
 * bands the style names, as cinx-web's `PageChrome` lays them out (a container-width unit is a tenth of an inch). The deck is static, so the
 * progress shows the scenes before this one as done, this one in the accent, and the rest as the track. Nothing is drawn without `components.json`.
 */
export function drawFrame(ctx: Ctx, dark: ChromeDark) {
  const lib = ctx.library;
  if (!lib) return;
  const spec: FrameSpec = frameSpec(lib, ctx.parts.frame);
  const n = lib.frame.numbers;
  const { slide } = ctx;
  const logos = ctx.logos;
  const hasLogo = Boolean(logos.light || logos.dark);
  // without a logo the frame style says what the brand spot shows; showing the lesson there takes the lesson's own spot
  const brandShows = hasLogo ? "logo" : spec.noLogo;
  const lessonAt: Corner = brandShows === "lesson" ? "none" : spec.lesson;
  const markIn = n.mark * H;
  const inTab = spec.id === "tab";
  const styleDark = isDarkColor(ctx.style.palette.bg);
  const ink = (spot: Corner) => (spot !== "none" && dark[spot] ? WHITE : color(ctx, "ink"));
  const mutedOpts = (spot: Corner) => (spot !== "none" && dark[spot] ? { color: WHITE, transparency: 20 } : { color: color(ctx, "muted") });
  const brand = color(ctx, "brand");
  const accent = color(ctx, "accent");
  const index = ctx.number - 1;
  const total = Math.max(1, ctx.total);

  const label = (value: string | Runs, x: number, cy: number, w: number, h: number, right: boolean, opts: Partial<TextOptions>) => {
    slide.addText(value, { x: right ? x - w : x, y: cy - h / 2, w, h, margin: 0, wrap: false, fit: "none", valign: "middle", align: right ? "right" : "left", lang: ctx.lang, ...opts } as TextOptions);
  };

  const brandPiece = (spot: Corner): Piece | null => {
    if (brandShows === "none") return null;
    if (brandShows === "lesson") {
      const text = clip(ctx.lessonTitle, 4, 9.6);
      const w = widthOf(text, 9.6, 0.58);
      return { w, h: 0.17, draw: (x, cy, right) => label(text, x, cy, w * 1.1, 0.2, right, { fontFace: ctx.face, fontSize: 9.6, bold: true, color: ink(spot) }) };
    }
    const inverse = inTab || (spot !== "none" && dark[spot]);
    const wantDark = inverse || styleDark;
    const bytes = wantDark ? logos.dark ?? logos.light : logos.light ?? logos.dark;
    if (bytes) {
      const size = imageSize(bytes);
      const w = size && size.h > 0 ? Math.min(markIn * 4, (markIn * size.w) / size.h) : markIn;
      const mime = bytes[0] === 0x89 ? "image/png" : "image/jpeg";
      return { w, h: markIn, draw: (x, cy, right) => slide.addImage({ data: `${mime};base64,${Buffer.from(bytes).toString("base64")}`, x: right ? x - w : x, y: cy - markIn / 2, w, h: markIn, altText: ctx.style.name }) };
    }
    const name = ctx.style.name;
    const gap = 0.095;
    const nameW = widthOf(name, 9.6, 0.6);
    const w = markIn + gap + nameW;
    return {
      w, h: markIn,
      draw: (x, cy, right) => {
        const left = right ? x - w : x;
        slide.addText(name.trim().charAt(0).toUpperCase() || "·", {
          x: left, y: cy - markIn / 2, w: markIn, h: markIn, shape: "roundRect", rectRadius: markIn * 0.28 * ctx.style.corner, fill: { color: inverse ? WHITE : brand }, line: { type: "none" },
          fontFace: ctx.face, fontSize: Math.round(markIn * 0.56 * 72 * 2) / 2, bold: true, color: inverse ? brand : WHITE, align: "center", valign: "middle", margin: 0, wrap: false, fit: "none", lang: ctx.lang,
        } as TextOptions);
        label(name, left + markIn + gap, cy, nameW * 1.1, 0.2, false, { fontFace: ctx.face, fontSize: 9.6, bold: true, color: inTab ? WHITE : ink(spot) });
      },
    };
  };

  const lessonPiece = (spot: Corner): Piece => {
    const text = clip(ctx.lessonTitle, 4, 8.4);
    const w = widthOf(text, 8.4, 0.55);
    return { w, h: 0.15, draw: (x, cy, right) => label(text, x, cy, w * 1.1, 0.2, right, { fontFace: ctx.face, fontSize: 8.4, bold: true, ...mutedOpts(spot) }) };
  };

  const numberPiece = (spot: Corner): Piece => {
    const at = two(ctx.number);
    switch (spec.pageNumber) {
      case "large": {
        const size = Math.round(n.large * H * 72 * 2) / 2;
        const w = widthOf(at, size, 0.6);
        return { w, h: size / 72, draw: (x, cy, right) => label(at, x, cy, w * 1.1, (size * 1.2) / 72, right, { fontFace: MONO, fontSize: size, color: ink(spot) }) };
      }
      case "pill": {
        const text = `${at} / ${two(total)}`;
        const w = widthOf(text, 8.4, 0.6) + 0.2;
        const h = (8.4 * 1.2) / 72 + 0.07;
        const r = ctx.style.corner < 0.6 ? Math.min(h / 2, 0.11 * ctx.style.corner) : h / 2;
        return {
          w, h,
          draw: (x, cy, right) => slide.addText(text, {
            x: right ? x - w : x, y: cy - h / 2, w, h, shape: "roundRect", rectRadius: r, fill: { color: brand }, line: { type: "none" }, fontFace: MONO, fontSize: 8.4, bold: true, color: WHITE,
            align: "center", valign: "middle", margin: 0, wrap: false, fit: "none", lang: ctx.lang,
          } as TextOptions),
        };
      }
      case "number": {
        const w = widthOf(at, 8.4, 0.6);
        return { w, h: 0.15, draw: (x, cy, right) => label(at, x, cy, w * 1.1, 0.2, right, { fontFace: MONO, fontSize: 8.4, bold: true, ...mutedOpts(spot) }) };
      }
      default: {
        const rest = ` / ${two(total)}`;
        const w = widthOf(at, 12.4, 0.6) + widthOf(rest, 9, 0.6);
        const muted = mutedOpts(spot);
        const runs: Runs = [
          { text: at, options: { fontSize: 12.5, bold: true, color: ink(spot) } },
          { text: rest, options: { fontSize: 9, ...muted } },
        ];
        return { w, h: 0.21, draw: (x, cy, right) => label(runs, x, cy, w * 1.1, 0.26, right, { fontFace: MONO }) };
      }
    }
  };

  const at = (spot: Corner): Piece[] =>
    [spec.logo === spot ? brandPiece(spot) : null, lessonAt === spot ? lessonPiece(spot) : null, spec.pageAt === spot ? numberPiece(spot) : null].filter((p): p is Piece => p !== null);

  const GROUP_GAP = 0.12;
  const BAND_GAP = 0.17;
  const EDGE = 0.5;
  const width = (pieces: Piece[]) => pieces.reduce((sum, p) => sum + p.w, 0) + Math.max(0, pieces.length - 1) * GROUP_GAP;
  const height = (pieces: Piece[]) => Math.max(0, ...pieces.map((p) => p.h));

  const progress = (kind: "segments" | "line" | "dots", x0: number, x1: number, cy: number, onDark: boolean) => {
    const track = onDark ? { color: WHITE, transparency: 70 } : { color: color(ctx, "line") };
    const done = onDark ? WHITE : brand;
    const none = { type: "none" } as const;
    const room = x1 - x0;
    if (room <= 0) return;
    if (kind === "line") {
      const h = n.line * H;
      slide.addShape("rect", { x: x0, y: cy - h / 2, w: room, h, fill: track, line: none });
      slide.addShape("rect", { x: x0, y: cy - h / 2, w: (room * (index + 1)) / total, h, fill: { color: accent }, line: none });
    } else if (kind === "dots") {
      const d = n.dot * H;
      for (let i = 0; i < total; i++) slide.addShape("ellipse", { x: x0 + i * (d + 0.07), y: cy - d / 2, w: d, h: d, fill: i === index ? { color: accent } : i < index ? { color: done } : track, line: none });
    } else {
      const h = 0.031;
      const gap = 0.047;
      const w = (room - (total - 1) * gap) / total;
      if (w <= 0) return;
      for (let i = 0; i < total; i++) slide.addShape("roundRect", { x: x0 + i * (w + gap), y: cy - h / 2, w, h, rectRadius: Math.min(h / 2, w / 2), fill: i === index ? { color: accent } : i < index ? { color: done } : track, line: none });
    }
  };

  const band = (where: "top" | "bottom") => {
    const [leftSpot, rightSpot]: [Spot, Spot] = where === "top" ? ["tl", "tr"] : ["bl", "br"];
    const left = at(leftSpot);
    const right = at(rightSpot);
    const kind = spec.progress !== "none" && spec.progressAt === where ? spec.progress : null;
    if (!left.length && !right.length && !kind) return;
    const tabbed = inTab && where === "top" && left.length > 0;
    const tabH = Math.max(n.tab.height * H, height(left));
    const progressH = kind === "segments" ? 0.031 : kind === "line" ? n.line * H : kind === "dots" ? n.dot * H : 0;
    const bandH = Math.max(tabbed ? tabH : height(left), height(right), progressH);
    const top = where === "top" ? (tabbed ? 0 : 0.24) : H - 0.17 - bandH;
    const cy = top + bandH / 2;
    const leftW = width(left);
    const leftTaken = tabbed ? leftW + 0.32 : leftW;
    if (tabbed) {
      // a tab hanging from the top edge: the bottom corners are the rounded ones
      slide.addShape("round2SameRect", { x: EDGE, y: 0, w: leftTaken, h: tabH, rectRadius: 0.1 * ctx.style.corner, flipV: true, fill: { color: brand }, line: { type: "none" } } as never);
    }
    let x = EDGE + (tabbed ? 0.16 : 0);
    for (const piece of left) {
      piece.draw(x, cy, false);
      x += piece.w + GROUP_GAP;
    }
    let rx = W - EDGE;
    for (const piece of [...right].reverse()) {
      piece.draw(rx, cy, true);
      rx -= piece.w + GROUP_GAP;
    }
    const rightW = width(right);
    if (kind) progress(kind, EDGE + (left.length ? leftTaken + BAND_GAP : 0), W - EDGE - (right.length ? rightW + BAND_GAP : 0), cy, dark[where === "top" ? "tm" : "bm"]);
  };
  band("top");
  band("bottom");
}

/** `text` cut with an ellipsis so that it fits `maxIn` inches at `sizePt`. */
function clip(text: string, maxIn: number, sizePt: number): string {
  const room = Math.floor((maxIn * 72) / (sizePt * 0.55));
  return text.length <= room ? text : `${text.slice(0, Math.max(1, room - 1)).trimEnd()}…`;
}
