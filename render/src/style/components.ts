import { deflateSync } from "node:zlib";
import type { ComponentPart, LessonStyle } from "../types.js";

export type Corner = "tl" | "tr" | "bl" | "br" | "none";

/** One style of the page frame (components.json › frame). */
export interface FrameSpec {
  id: string;
  logo: Corner;
  lesson: Corner;
  progress: "segments" | "line" | "dots" | "none";
  progressAt: "top" | "bottom";
  pageNumber: "fraction" | "large" | "pill" | "number";
  pageAt: Corner;
  noLogo: "owner" | "lesson" | "none";
}

interface Styled<T = { id: string; takes?: Record<string, number> }, N = Record<string, number>> {
  default: string;
  styles: T[];
  numbers: N;
}

/** `contracts/lesson-style/components.json`: how each part of a page is drawn, and the numbers (shares of the page height) cinx-web and render share. */
export interface Components {
  frame: Styled<FrameSpec, { edge: number; band: number; mark: number; tab: { width: number; height: number }; line: number; dot: number; large: number }>;
  background: { numbers: { grain: number; margin: number } };
  code: Styled<{ id: string; takes?: Record<string, number> }, { bar: number; dot: number; gutter: number; rule: number }>;
  card: Styled<{ id: string }, { border: number; firm: number; offset: number; strip: number }>;
  list: Styled<{ id: string; takes?: Record<string, number> }, { numeral: number; dash: number; check: number; hairline: number }>;
  heading: Styled<
    { id: string; takes?: Record<string, number> },
    { rule: { height: number; width: number; gap: number }; bar: { width: number; gap: number }; kicker: { size: number; gap: number }; badge: { size: number; gap: number } }
  >;
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const numbers = (o: unknown, keys: string[]) => isObject(o) && keys.every((k) => typeof o[k] === "number");
const styled = (o: unknown, keys: string[]) =>
  isObject(o) && typeof o.default === "string" && Array.isArray(o.styles) && o.styles.every((s) => isObject(s) && typeof s.id === "string") && o.styles.some((s) => (s as { id: string }).id === o.default) && numbers(o.numbers, keys);

/** The parsed `components.json`, or an error when it does not have the shape components.json has in contracts/lesson-style. */
export function readComponents(raw: unknown): Components {
  const c = (isObject(raw) ? raw : {}) as Record<string, Record<string, unknown>>;
  const nums = (part: string) => (isObject(c[part]?.numbers) ? (c[part].numbers as Record<string, unknown>) : {});
  const heading = nums("heading");
  const frameStyles = Array.isArray(c.frame?.styles) ? (c.frame.styles as Record<string, unknown>[]) : [];
  const ok =
    styled(c.frame, ["edge", "band", "mark", "line", "dot", "large"]) && numbers(nums("frame").tab, ["width", "height"]) &&
    frameStyles.every((s) => ["logo", "lesson", "progress", "progressAt", "pageNumber", "pageAt", "noLogo"].every((k) => typeof s[k] === "string")) &&
    isObject(c.background) && numbers(nums("background"), ["grain", "margin"]) && styled(c.code, ["bar", "dot", "gutter", "rule"]) && styled(c.card, ["border", "firm", "offset", "strip"]) &&
    styled(c.list, ["numeral", "dash", "check", "hairline"]) && styled(c.heading, []) && numbers(heading.rule, ["height", "width", "gap"]) && numbers(heading.bar, ["width", "gap"]) &&
    numbers(heading.kicker, ["size", "gap"]) && numbers(heading.badge, ["size", "gap"]);
  if (!ok) throw new Error("components.json does not have the shape components.json has in contracts/lesson-style");
  return c as unknown as Components;
}

/** The id each part of a page is drawn with. */
export type Parts = Record<ComponentPart, string>;

/** Today's look, with no library to ask: also what a missing library draws. */
const FALLBACK: Parts = { frame: "classic", code: "card", card: "soft", list: "plain", heading: "plain" };

/** The style of each part for a course: the art direction's pick, or the part's default for a missing or unknown id (BR-AIS-42). */
export function partsOf(style: Pick<LessonStyle, "artDirection">, library: Components | null): Parts {
  const out: Parts = { ...FALLBACK };
  if (!library) return out;
  const picked = style.artDirection?.components ?? {};
  for (const part of Object.keys(out) as ComponentPart[]) {
    out[part] = library[part].default;
    const id = picked[part];
    if (typeof id === "string" && library[part].styles.some((s) => s.id === id)) out[part] = id;
  }
  return out;
}

export const frameSpec = (library: Components, id: string): FrameSpec => library.frame.styles.find((s) => s.id === id) ?? library.frame.styles.find((s) => s.id === library.frame.default) ?? library.frame.styles[0];

/** What a style adds around its content, as shares of the page height; zero for a style that adds nothing. */
export function takes(library: Components | null, part: "code" | "list" | "heading", id: string): Record<string, number> {
  return (library?.[part].styles as { id: string; takes?: Record<string, number> }[] | undefined)?.find((s) => s.id === id)?.takes ?? {};
}

// ---------------------------------------------------------------- paper grain

/** The CRC-32 of a PNG chunk. */
function crc32(bytes: Uint8Array): number {
  let c = ~0;
  for (const b of bytes) {
    c ^= b;
    for (let k = 0; k < 8; k++) c = c & 1 ? (c >>> 1) ^ 0xedb88320 : c >>> 1;
  }
  return ~c >>> 0;
}

const chunk = (type: string, data: Uint8Array): Buffer => {
  const out = Buffer.alloc(12 + data.length);
  out.writeUInt32BE(data.length, 0);
  out.write(type, 4, "ascii");
  Buffer.from(data).copy(out, 8);
  out.writeUInt32BE(crc32(out.subarray(4, 8 + data.length)), 8 + data.length);
  return out;
};

/**
 * The paper's grain as a PNG: black speckle at four strengths of transparency, 2 bits a pixel (a 640 by 360 sheet is about 60 KB), from a fixed seed so a
 * deck is the same every time. `strength` is the share of ink the average speck has (components.json › background › numbers.grain, which cinx-web
 * lays over the page at that opacity: a fractal noise that is about half transparent on average, so the two halve it; the four levels run 0 to 2x that average).
 */
export function grainPng(strength: number, width = 640, height = 360): Uint8Array {
  const top = Math.max(1, Math.round(strength * 255));
  const alphas = [0, Math.round(top / 3), Math.round((2 * top) / 3), top];
  let seed = 0x9e3779b9;
  const next = () => {
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  const stride = Math.ceil(width / 4);
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) raw[y * (stride + 1) + 1 + (x >> 2)] |= Math.min(3, Math.floor(next() * 4)) << (6 - 2 * (x & 3));
  }
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header[8] = 2;
  header[9] = 3;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk("IHDR", header), chunk("PLTE", Buffer.alloc(12)), chunk("tRNS", Buffer.from(alphas)),
    chunk("IDAT", deflateSync(raw, { level: 9 })), chunk("IEND", Buffer.alloc(0)),
  ]);
}
