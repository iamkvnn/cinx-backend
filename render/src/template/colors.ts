import type { FontId } from "../types.js";
import type { El } from "./ooxml.js";

const clamp = (n: number, lo = 0, hi = 255) => Math.min(hi, Math.max(lo, n));
const hex2 = (n: number) => Math.round(clamp(n)).toString(16).padStart(2, "0").toUpperCase();

const toRgb = (hex: string): [number, number, number] => [parseInt(hex.slice(0, 2), 16), parseInt(hex.slice(2, 4), 16), parseInt(hex.slice(4, 6), 16)];
const fromRgb = ([r, g, b]: [number, number, number]) => `${hex2(r)}${hex2(g)}${hex2(b)}`;

function toHsl([r, g, b]: [number, number, number]): [number, number, number] {
  const [rn, gn, bn] = [r / 255, g / 255, b / 255];
  const max = Math.max(rn, gn, bn);
  const min = Math.min(rn, gn, bn);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  const h = max === rn ? (gn - bn) / d + (gn < bn ? 6 : 0) : max === gn ? (bn - rn) / d + 2 : (rn - gn) / d + 4;
  return [h / 6, s, l];
}

function fromHsl([h, s, l]: [number, number, number]): [number, number, number] {
  if (s === 0) return [l * 255, l * 255, l * 255];
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  const channel = (t0: number) => {
    const t = t0 < 0 ? t0 + 1 : t0 > 1 ? t0 - 1 : t0;
    return 255 * (t < 1 / 6 ? p + (q - p) * 6 * t : t < 1 / 2 ? q : t < 2 / 3 ? p + (q - p) * (2 / 3 - t) * 6 : p);
  };
  return [channel(h + 1 / 3), channel(h), channel(h - 1 / 3)];
}

/** lumMod / lumOff / tint / shade of a colour element's children; other transforms (alpha, satMod) are ignored. */
function transform(base: string, el: El): string {
  let rgb = toRgb(base);
  for (const t of el.kids) {
    const v = Number(t.attrs.val) / 100000;
    if (!Number.isFinite(v)) continue;
    if (t.name === "lumMod" || t.name === "lumOff") {
      const [h, s, l] = toHsl(rgb);
      rgb = fromHsl([h, s, clamp(t.name === "lumMod" ? l * v : l + v, 0, 1)]);
    } else if (t.name === "tint") rgb = rgb.map((c) => c * v + 255 * (1 - v)) as [number, number, number];
    else if (t.name === "shade") rgb = rgb.map((c) => c * v) as [number, number, number];
  }
  return fromRgb(rgb);
}

const PRESET: Record<string, string> = { black: "000000", white: "FFFFFF", red: "FF0000", green: "008000", blue: "0000FF", yellow: "FFFF00", gray: "808080", grey: "808080" };

export interface ColorContext {
  /** Theme colour slots: dk1, lt1, dk2, lt2, accent1..6, hlink, folHlink. */
  theme: Record<string, string>;
  /** bg1/tx1/bg2/tx2 to a theme slot, from the slide master (or the layout's own override). */
  clrMap: Record<string, string>;
}

const HEX = /^[0-9A-Fa-f]{6}$/;

/** The colour a colour element (`srgbClr`, `schemeClr`, `sysClr`, `prstClr`) names, as `#RRGGBB`; undefined for `phClr` and unknowns. */
export function colorOf(el: El, ctx: ColorContext): string | undefined {
  let base: string | undefined;
  if (el.name === "srgbClr") base = HEX.test(el.attrs.val ?? "") ? el.attrs.val : undefined;
  else if (el.name === "schemeClr") {
    const slot = el.attrs.val ?? "";
    base = ctx.theme[ctx.clrMap[slot] ?? slot];
  } else if (el.name === "sysClr") base = HEX.test(el.attrs.lastClr ?? "") ? el.attrs.lastClr : el.attrs.val === "window" ? "FFFFFF" : "000000";
  else if (el.name === "prstClr") base = PRESET[(el.attrs.val ?? "").toLowerCase()];
  if (!base) return undefined;
  return `#${transform(base.toUpperCase(), el)}`;
}

/** The first colour among the children of `el` (a `solidFill`, a `gs`, or a `defRPr` carrying one). */
export function firstColor(el: El | undefined, ctx: ColorContext): string | undefined {
  for (const k of el?.kids ?? []) {
    const c = colorOf(k, ctx);
    if (c) return c;
  }
  return undefined;
}

const has = (s: string, ...words: string[]) => words.some((w) => s.includes(w));

/**
 * The listed face nearest to a template's font (BR-AIS-11): serif families to Noto Serif, Vietnamese-first faces to Be Vietnam Pro,
 * geometric sans to Plus Jakarta Sans, everything else to Noto Sans.
 */
export function mapFont(family: string): FontId {
  const f = family.toLowerCase().trim();
  if (has(f, "jakarta")) return "jakarta";
  if (has(f, "vietnam") || /^(svn|utm|vni|vnf)[- ]/.test(f)) return "bevietnam";
  if (f.includes("noto serif")) return "noto-serif";
  if (f.includes("noto sans")) return "noto-sans";
  if (!f.includes("sans")) {
    if (has(f, "times", "georgia", "garamond", "cambria", "palatino", "book antiqua", "bookman", "baskerville", "didot", "minion", "playfair", "merriweather", "lora", "pt serif", "source serif", "constantia", "rockwell", "cormorant", "crimson", "charter", "serif") || /^century( schoolbook)?$/.test(f)) {
      return "noto-serif";
    }
  }
  if (has(f, "montserrat", "poppins", "inter", "century gothic", "futura", "avenir", "gotham", "nunito", "raleway", "quicksand", "dm sans", "manrope", "urbanist", "sora", "outfit", "lexend", "proxima", "gilroy", "circular", "product sans", "google sans", "work sans", "josefin") && !f.includes("interstate")) {
    return "jakarta";
  }
  return "noto-sans";
}

/** True when the family already is the listed face, so nothing was replaced. */
export function isListedFace(family: string, to: FontId): boolean {
  const f = family.toLowerCase().trim();
  return (to === "jakarta" && f === "plus jakarta sans") || (to === "bevietnam" && (f === "be vietnam pro" || f === "be vietnam")) || (to === "noto-sans" && f === "noto sans") || (to === "noto-serif" && f === "noto serif");
}

