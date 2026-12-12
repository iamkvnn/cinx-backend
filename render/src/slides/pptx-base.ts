import type PptxModule from "pptxgenjs";
import type { Components, Parts } from "../style/components.js";
import type { LayoutData, LayoutMetrics } from "../style/layout-data.js";
import type { GridCell, LayoutDecor, LayoutGrid, LessonStyle, PaletteKey, Surface } from "../types.js";

export type Pptx = InstanceType<typeof PptxModule.default>;
export type Slide = ReturnType<Pptx["addSlide"]>;
export type TextOptions = NonNullable<Parameters<Slide["addText"]>[1]>;

/** The slide is 10 by 5.625 inches (LAYOUT_16x9), so one unit of a layout length (a fraction of the page height) is `H` inches. */
export const W = 10;
export const H = 5.625;
export const MONO = "Courier New";
export const WHITE = "FFFFFF";
export const CODE_INK = "E5E7EB";
export const FACES = { jakarta: "Plus Jakarta Sans", bevietnam: "Be Vietnam Pro", "noto-sans": "Noto Sans", "noto-serif": "Noto Serif" } as const;
export const RADIUS = 0.022;
export const DARK: readonly Surface[] = ["brand", "deep"];

export interface DeckLogos {
  light?: Uint8Array;
  dark?: Uint8Array;
}

export interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

/** What drawing a scene needs besides the scene itself. */
export interface Ctx {
  slide: Slide;
  pptx: Pptx;
  style: LessonStyle;
  metrics: LayoutMetrics;
  /** The page grid the variant's cells count on (24 by 12, or 12 by 6 for sets made before it). */
  grid: LayoutGrid;
  data: LayoutData;
  /** `components.json`, or null when the image has none: then no frame and every part draws its default. */
  library: Components | null;
  /** The style of each page part for the course. */
  parts: Parts;
  logos: DeckLogos;
  lang: string;
  face: string;
  iconsOn: boolean;
  /** The page's own background is brand or deep. */
  pageDark: boolean;
  /** The scene's 1-based place in the lesson, for a `sceneNumber` glyph, the frame's page number and the heading styles. */
  number: number;
  /** How many scenes the deck has. */
  total: number;
  lessonTitle: string;
  heading: string;
}

export const hex = (color: string) => color.replace("#", "").toUpperCase();
export const color = (ctx: Ctx, role: PaletteKey) => hex(ctx.style.palette[role]);
export const pt = (fraction: number) => fraction * H * 72;
export const half = (n: number) => Math.round(n * 2) / 2;
/** pptxgenjs turns a shape, text box or picture clockwise around its centre, in degrees. */
export const turned = (degrees: number | undefined) => (degrees ? { rotate: degrees } : {});
export const isDark = (surface: Surface, pageDark: boolean) => (surface === "none" ? pageDark : DARK.includes(surface));
export const radius = (ctx: Ctx, box: Box) => Math.min(RADIUS * H * ctx.style.corner, Math.min(box.w, box.h) / 2);
/** An SVG document as the data of a picture. */
export const svgData = (svg: string) => `image/svg+xml;base64,${Buffer.from(svg).toString("base64")}`;

/** The colour of `over` laid on `under` at `share` of `over` (`RRGGBB`), for a tint PowerPoint would otherwise need transparency for. */
export function mix(over: string, under: string, share: number): string {
  const channel = (shift: number) => Math.round(((parseInt(over, 16) >> shift) & 255) * share + ((parseInt(under, 16) >> shift) & 255) * (1 - share));
  return [16, 8, 0].map((shift) => channel(shift).toString(16).padStart(2, "0")).join("").toUpperCase();
}

/** A region's rectangle on the page grid, in inches: the margins and gutter are layout-metrics.json's (grid.left and right are fractions of the width), the cell count is the set's. */
export function cellBox(m: LayoutMetrics, grid: LayoutGrid, at: GridCell): Box {
  const g = m.grid;
  const gap = g.gutter * H;
  const cw = (W * (1 - g.left - g.right) - (grid.cols - 1) * gap) / grid.cols;
  const ch = (H * (1 - g.top - g.bottom) - (grid.rows - 1) * gap) / grid.rows;
  return { x: W * g.left + (at.col - 1) * (cw + gap), y: H * g.top + (at.row - 1) * (ch + gap), w: at.colSpan * cw + (at.colSpan - 1) * gap, h: at.rowSpan * ch + (at.rowSpan - 1) * gap };
}

/** A decor shape's rectangle; with `bleed` it reaches the page edge on every side the shape touches the grid's edge. */
export function decorBox(m: LayoutMetrics, grid: LayoutGrid, d: LayoutDecor): Box {
  const box = cellBox(m, grid, d.at);
  if (!d.bleed) return box;
  const right = box.x + box.w;
  const bottom = box.y + box.h;
  if (d.at.col === 1) box.x = 0;
  if (d.at.col + d.at.colSpan - 1 >= grid.cols) box.w = W - box.x;
  else box.w = right - box.x;
  if (d.at.row === 1) box.y = 0;
  if (d.at.row + d.at.rowSpan - 1 >= grid.rows) box.h = H - box.y;
  else box.h = bottom - box.y;
  return box;
}


/** The size of a PNG or JPEG from its header, or null. */
export function imageSize(bytes: Uint8Array): { w: number; h: number } | null {
  const b = Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (b.length > 24 && b.readUInt32BE(0) === 0x89504e47) return { w: b.readUInt32BE(16), h: b.readUInt32BE(20) };
  if (b[0] === 0xff && b[1] === 0xd8) {
    for (let i = 2; i + 9 < b.length; ) {
      if (b[i] !== 0xff) return null;
      const marker = b[i + 1];
      if (marker >= 0xc0 && marker <= 0xcf && ![0xc4, 0xc8, 0xcc].includes(marker)) return { h: b.readUInt16BE(i + 5), w: b.readUInt16BE(i + 7) };
      i += 2 + b.readUInt16BE(i + 2);
    }
  }
  return null;
}


/** Whether a colour is dark enough that a page of it takes the dark variant of the logo (the web's `isDark`: relative luminance under 0.18). */
export function isDarkColor(rgb: string): boolean {
  const n = parseInt(rgb.replace("#", ""), 16);
  const [r, g, b] = [(n >> 16) & 255, (n >> 8) & 255, n & 255].map((c) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b < 0.18;
}
