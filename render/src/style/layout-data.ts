import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { config } from "../config.js";
import { readComponents, type Components } from "./components.js";
import type { Illustration, LayoutDecor, PaletteKey, TypeStep } from "../types.js";

/** `contracts/lesson-style/layout-metrics.json`: the numbers every renderer of a layout set shares. */
export interface LayoutMetrics {
  grid: { cols: number; rows: number; left: number; right: number; top: number; bottom: number; gutter: number };
  steps: Record<TypeStep, { size: number; lineHeight: number; weight: number }>;
  defaultStep: Record<string, TypeStep>;
  minScale: number;
  codeLineHeight: number;
  itemPadding: Record<string, number>;
  markerWidth: Record<string, number>;
  gap: Record<"tight" | "normal" | "loose", number>;
  /** decor `glyph`: font weight, and the share of its box height the type fills. */
  glyph: { weight: number; fill: number };
  /** decor `pattern`: lengths in page heights; spacing is multiplied by the pattern's scale. */
  pattern: { spacing: number; stroke: number; dot: number; defaultScale: number };
  /** region `emphasis`: lengths in page heights. */
  emphasis: { stroke: number; outset: number; handle: number; underline: { height: number; width: number; gap: number } };
}

/** One icon's artwork: SVG node data in a square artboard, never markup. */
export interface IconArt {
  viewBox: number;
  stroke: boolean;
  nodes: [string, Record<string, string>][];
}

export interface LayoutData {
  metrics: LayoutMetrics;
  /** Every icon of every pack, by id `pack:name`. */
  icons: ReadonlyMap<string, IconArt>;
  /** `components.json`; null when the file is not there (an image built before it), and every part then draws its default. */
  components: Components | null;
}

/** What may be drawn: the elements and attributes of icons/pack.schema.json. Anything else in a pack file is dropped. */
const TAGS = new Set(["path", "circle", "rect", "line", "polyline", "polygon", "ellipse"]);
const ATTRS = new Set(["d", "cx", "cy", "r", "rx", "ry", "x", "y", "width", "height", "x1", "y1", "x2", "y2", "points"]);

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

function readMetrics(raw: unknown): LayoutMetrics {
  const m = raw as Partial<LayoutMetrics> | null;
  const numbers = (o: unknown, keys: string[]) => isObject(o) && keys.every((k) => typeof o[k] === "number");
  if (
    !m || !numbers(m.grid, ["cols", "rows", "left", "right", "top", "bottom", "gutter"]) || !isObject(m.steps) || !isObject(m.defaultStep) ||
    typeof m.minScale !== "number" || typeof m.codeLineHeight !== "number" || !isObject(m.itemPadding) || !isObject(m.markerWidth) || !numbers(m.gap, ["tight", "normal", "loose"]) ||
    !numbers(m.glyph, ["weight", "fill"]) || !numbers(m.pattern, ["spacing", "stroke", "dot", "defaultScale"]) || !numbers(m.emphasis, ["stroke", "outset", "handle"]) || !numbers((m.emphasis as { underline?: unknown }).underline, ["height", "width", "gap"])
  ) {
    throw new Error("layout-metrics.json does not have the shape layout-metrics.json has in contracts/lesson-style");
  }
  return m as LayoutMetrics;
}

/** The icons of one pack file, or none when the file is not an icon pack (the folder also holds the generator's inputs). */
function readPack(raw: unknown): [string, IconArt][] {
  if (!isObject(raw) || typeof raw.pack !== "string" || typeof raw.viewBox !== "number" || typeof raw.stroke !== "boolean" || !Array.isArray(raw.icons)) return [];
  const out: [string, IconArt][] = [];
  for (const icon of raw.icons as unknown[]) {
    if (!isObject(icon) || typeof icon.name !== "string" || !Array.isArray(icon.nodes)) continue;
    const nodes: IconArt["nodes"] = [];
    for (const node of icon.nodes as unknown[]) {
      if (!Array.isArray(node) || typeof node[0] !== "string" || !TAGS.has(node[0]) || !isObject(node[1])) continue;
      const attrs = Object.fromEntries(Object.entries(node[1]).filter(([k, v]) => ATTRS.has(k) && typeof v === "string")) as Record<string, string>;
      nodes.push([node[0], attrs]);
    }
    if (nodes.length) out.push([`${raw.pack}:${icon.name}`, { viewBox: raw.viewBox, stroke: raw.stroke, nodes }]);
  }
  return out;
}

const cache = new Map<string, Promise<LayoutData>>();

/**
 * Reads `layout-metrics.json` and the icon packs (`icons/*.json`) from `dir`, once per directory. `dir` is `RENDER_LESSON_STYLE_DIR`, by
 * default the checkout's `contracts/lesson-style`; the image copies those files to /app/contracts/lesson-style. A missing metrics file
 * is an error (a layout set cannot be drawn without it); a missing or unreadable icon folder only means no icons, and a missing
 * `components.json` only means no page frame and the default look of every part.
 */
export function loadLayoutData(dir: string = config.lessonStyleDir): Promise<LayoutData> {
  let loaded = cache.get(dir);
  if (!loaded) {
    loaded = readLayoutData(dir);
    cache.set(dir, loaded);
    loaded.catch(() => cache.delete(dir));
  }
  return loaded;
}

async function readLayoutData(dir: string): Promise<LayoutData> {
  const metrics = readMetrics(JSON.parse(await readFile(join(dir, "layout-metrics.json"), "utf8")));
  const icons = new Map<string, IconArt>();
  const files = await readdir(join(dir, "icons")).catch(() => [] as string[]);
  for (const file of files.filter((f) => f.endsWith(".json")).sort()) {
    try {
      for (const [id, art] of readPack(JSON.parse(await readFile(join(dir, "icons", file), "utf8")))) icons.set(id, art);
    } catch {
      // a file that is not JSON is not a pack
    }
  }
  const components = await readFile(join(dir, "components.json"), "utf8").then((text) => readComponents(JSON.parse(text)), (err: NodeJS.ErrnoException) => {
    if (err.code === "ENOENT") return null;
    throw err;
  });
  return { metrics, icons, components };
}

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

/** The icon as an SVG document, built from the pack's node data only, drawn in `color` (`RRGGBB`). */
export function iconSvg(art: IconArt, color: string): string {
  const hex = /^[0-9A-Fa-f]{6}$/.test(color) ? color : "000000";
  const paint = art.stroke ? `fill="none" stroke="#${hex}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"` : `fill="#${hex}"`;
  const body = art.nodes.map(([tag, attrs]) => `<${tag}${Object.entries(attrs).map(([k, v]) => ` ${k}="${esc(v)}"`).join("")}/>`).join("");
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${art.viewBox} ${art.viewBox}" width="${art.viewBox}" height="${art.viewBox}" ${paint}>${body}</svg>`;
}

/** The check box of the `check` list style as an SVG document in `color` (`RRGGBB`): the same 24-unit drawing cinx-web uses. */
export function checkSvg(color: string): string {
  const hex = /^[0-9A-Fa-f]{6}$/.test(color) ? color : "000000";
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="#${hex}" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="2" width="20" height="20" rx="4"/><path d="M7 12.5l3.2 3.2L17 9"/></svg>`;
}

const roleHex = (palette: Record<PaletteKey, string>, role: unknown): string | null => {
  const value = typeof role === "string" && role in palette ? palette[role as PaletteKey] : null;
  return value && /^#[0-9A-Fa-f]{6}$/.test(value) ? value : null;
};
const num = (v: unknown, fallback?: number): string | null => (typeof v === "number" && Number.isFinite(v) ? String(v) : fallback === undefined ? null : String(fallback));

/** The numeric and path attributes an illustration node may carry, by tag; the rest of a node is paint (roles) and never copied as is. */
const GEOMETRY: Record<string, string[]> = {
  path: ["d"], circle: ["cx", "cy", "r"], rect: ["x", "y", "width", "height", "rx", "ry"], line: ["x1", "y1", "x2", "y2"],
  polyline: ["points"], polygon: ["points"], ellipse: ["cx", "cy", "rx", "ry"],
};

/**
 * A scene's illustration as an SVG document, built from its node data only (never markup from the request): geometry attributes are
 * numbers or path/point strings the request check already limited, and paint is a role of `palette`, an absent one meaning none.
 * The 0-100 box is stretched over the image, which is sized to the illustration's `aspect`.
 */
export function illustrationSvg(art: Illustration, palette: Record<PaletteKey, string>, opacity = 1): string {
  const body = art.nodes.map(([tag, attrs]) => {
    const geometry = (GEOMETRY[tag] ?? []).flatMap((k) => {
      const v = attrs[k];
      const out = k === "d" || k === "points" ? (typeof v === "string" && /^[MLHVCSQTAZmlhvcsqtaz0-9 ,.\-]+$/.test(v) ? v : null) : num(v);
      return out === null ? [] : [` ${k}="${esc(out)}"`];
    });
    const fill = roleHex(palette, attrs.fill);
    const stroke = roleHex(palette, attrs.stroke);
    const width = typeof attrs.strokeWidth === "number" ? Math.min(6, Math.max(0.25, attrs.strokeWidth)) : 1;
    const opacity = typeof attrs.opacity === "number" ? Math.min(1, Math.max(0.1, attrs.opacity)) : 1;
    const paint = ` fill="${fill ?? "none"}" stroke="${stroke ?? "none"}"${stroke ? ` stroke-width="${width}"` : ""}${attrs.round === true ? ' stroke-linecap="round" stroke-linejoin="round"' : ""}${opacity < 1 ? ` opacity="${opacity}"` : ""}`;
    return `<${tag}${geometry.join("")}${paint}/>`;
  });
  const all = opacity < 1 ? `<g opacity="${Math.min(1, Math.max(0.05, opacity))}">${body.join("")}</g>` : body.join("");
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" preserveAspectRatio="none">${all}</svg>`;
}

/**
 * A decor shape that PowerPoint has no plain shape for (a polygon, a path) or no fill API for (a gradient), as an SVG document that
 * fills its image: polygon points and path data are in the shape's own 0-100 box, stretched over the box. `radius` (fractions of the
 * box's width and height) rounds a rect. The gradient runs from `fill` to the role `to` along a CSS-style `angle` (0 up, 90 right).
 */
export function shapeSvg(decor: Pick<LayoutDecor, "shape" | "fill" | "points" | "d" | "gradient" | "opacity">, palette: Record<PaletteKey, string>, radius?: { rx: number; ry: number }): string {
  const fill = roleHex(palette, decor.fill) ?? "#000000";
  let paint = `fill="${fill}"`;
  let defs = "";
  if (decor.gradient) {
    const to = roleHex(palette, decor.gradient.to) ?? fill;
    const a = (((decor.gradient.angle ?? 180) % 360) * Math.PI) / 180;
    const half = (Math.abs(Math.sin(a)) + Math.abs(Math.cos(a))) / 2;
    const at = (n: number) => Math.round(n * 10000) / 10000;
    defs = `<defs><linearGradient id="g" x1="${at(0.5 - Math.sin(a) * half)}" y1="${at(0.5 + Math.cos(a) * half)}" x2="${at(0.5 + Math.sin(a) * half)}" y2="${at(0.5 - Math.cos(a) * half)}"><stop offset="0" stop-color="${fill}"/><stop offset="1" stop-color="${to}"/></linearGradient></defs>`;
    paint = 'fill="url(#g)"';
  }
  if (typeof decor.opacity === "number" && decor.opacity < 1) paint += ` fill-opacity="${Math.min(1, Math.max(0.05, decor.opacity))}"`;
  let shape: string;
  switch (decor.shape) {
    case "polygon": shape = `<polygon points="${esc(/^[0-9. ,]+$/.test(decor.points ?? "") ? (decor.points as string) : "0,0")}" ${paint}/>`; break;
    case "path": shape = `<path d="${esc(/^[MLHVCSQTAZmlhvcsqtaz0-9 ,.\-]+$/.test(decor.d ?? "") ? (decor.d as string) : "M0 0")}" ${paint}/>`; break;
    case "circle": shape = `<circle cx="50" cy="50" r="50" ${paint}/>`; break;
    default: shape = `<rect width="100" height="100"${radius ? ` rx="${Math.round(radius.rx * 10000) / 100}" ry="${Math.round(radius.ry * 10000) / 100}"` : ""} ${paint}/>`;
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" preserveAspectRatio="none">${defs}${shape}</svg>`;
}

/**
 * A decor shape's repeating pattern as an SVG document, in the fill role at the shape's opacity, replacing the flat fill. `size` is the
 * shape's width and height in page heights, so the spacing and strokes of `rules` (page-height fractions) come out true: one SVG unit
 * is a thousandth of the page height. A polygon is clipped to its points (0-100 box, stretched), a rect to its rounded corners.
 * Lines are single paths; dots are round-capped dashes of zero length, so the document stays small however fine the scale.
 */
export function patternSvg(
  decor: Pick<LayoutDecor, "fill" | "points" | "opacity" | "pattern">, palette: Record<PaletteKey, string>, size: { w: number; h: number }, rules: LayoutMetrics["pattern"], radius?: { rx: number; ry: number },
): string {
  const kind = decor.pattern?.kind ?? "grid";
  const W = Math.max(1, size.w * 1000);
  const H = Math.max(1, size.h * 1000);
  const step = Math.max(2, rules.spacing * (decor.pattern?.scale ?? rules.defaultScale) * 1000);
  const at = (n: number) => Math.round(n * 100) / 100;
  const color = roleHex(palette, decor.fill) ?? "#000000";
  const across = (to: number, f: (v: number) => string) => {
    let out = "";
    for (let v = 0; v <= to + 1e-6 && out.length < 400000; v += step) out += f(at(v));
    return out;
  };
  const rows = across(H, (y) => `M0 ${y}H${at(W)}`);
  const cols = across(W, (x) => `M${x} 0V${at(H)}`);
  const slant = (() => {
    const d = step * Math.SQRT2;
    let out = "";
    for (let x = -H; x <= W + 1e-6 && out.length < 400000; x += d) out += `M${at(x)} ${at(H)}L${at(x + H)} 0`;
    return out;
  })();
  const stroke = `fill="none" stroke="${color}" stroke-width="${at(rules.stroke * 1000)}"`;
  let body: string;
  switch (kind) {
    case "dots": body = `<path d="${rows}" fill="none" stroke="${color}" stroke-width="${at(rules.dot * 1000)}" stroke-linecap="round" stroke-dasharray="0 ${at(step)}"/>`; break;
    case "stripes": body = `<path d="${rows}" ${stroke}/>`; break;
    case "diagonal": body = `<path d="${slant}" ${stroke}/>`; break;
    default: body = `<path d="${rows}${cols}" ${stroke}/>`;
  }
  const pts = /^[0-9. ,]+$/.test(decor.points ?? "") ? (decor.points as string).trim().split(/[\s,]+/).map(Number) : null;
  let clip = "";
  if (pts && pts.length >= 6 && pts.length % 2 === 0) {
    const polygon = Array.from({ length: pts.length / 2 }, (_, i) => `${at((pts[2 * i] * W) / 100)},${at((pts[2 * i + 1] * H) / 100)}`);
    clip = `<clipPath id="c"><polygon points="${polygon.join(" ")}"/></clipPath>`;
  } else if (radius && (radius.rx > 0 || radius.ry > 0)) {
    clip = `<clipPath id="c"><rect width="${at(W)}" height="${at(H)}" rx="${at(radius.rx * W)}" ry="${at(radius.ry * H)}"/></clipPath>`;
  }
  const opacity = typeof decor.opacity === "number" && decor.opacity < 1 ? ` opacity="${Math.min(1, Math.max(0.05, decor.opacity))}"` : "";
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${at(W)} ${at(H)}" preserveAspectRatio="none">${clip ? `<defs>${clip}</defs>` : ""}<g${clip ? ' clip-path="url(#c)"' : ""}${opacity}>${body}</g></svg>`;
}
