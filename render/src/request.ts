import { FINE_GRID, LEGACY_GRID, SLOT } from "./style/layout-resolve.js";
import {
  ALIGNS, BUILD_KINDS, DECOR_FILLS, DECOR_SHAPES, EMPHASES, GLYPH_SOURCES, PATTERN_KINDS, FAMILY_A_LAYOUTS, FLOWS, FONT_IDS, GAPS, GRADIENT_TARGETS, ILLUSTRATION_ROLES, ILLUSTRATION_TAGS, MARKERS, MAPPED_KINDS,
  MAX_ICON_LENGTH, MAX_ILLUSTRATION_NODES, MAX_LABEL_LENGTH, MAX_LAYOUT_LENGTH, PAGE_BACKGROUNDS, REGION_ROLES, SCENE_KINDS, STYLE_PALETTE_KEYS, SURFACES, TONES, TYPE_STEPS,
  COMPONENT_PARTS, type ArtDirection, type Box, type BuildKind, type CodeStep, type ComponentChoice, type GridCell, type Illustration, type IllustrationAttrs, type LayoutDecor, type LayoutGrid, type LayoutItems, type LayoutRegion,
  type LayoutSet, type LayoutVariant, type LessonBuildRequested, type LessonScene, type LessonStyle, type OutputKeys, type SceneColumn, type SceneKind,
  type StyleTemplate, type TemplateLayout, type TemplateMapping, type TemplateShape, type TemplateText,
} from "./types.js";

/** A body nobody can answer: not JSON, or no build id to put on a result. It goes to the dead-letter queue. */
export class Unreportable extends Error {}

/** A request that names its build but breaks the contract; the answer is `render.lesson.build.failed` INVALID_REQUEST. */
export class InvalidRequest extends Error {
  constructor(readonly buildId: string, message: string) {
    super(message);
  }
}

const MAX_SCENES = 40;
const MAX_TITLE = 200;
/** The object keys each kind writes; a request without them cannot be answered with files. */
const REQUIRED_KEYS: Record<BuildKind, (keyof OutputKeys)[]> = {
  READING_PDF: ["pdf"],
  VIDEO: ["video", "subtitles"],
  SLIDES: ["pdf", "pptx"],
  VOICE_SAMPLE: ["audio"],
};

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const nonEmpty = (v: unknown): v is string => typeof v === "string" && v.length > 0;
const isStrings = (v: unknown): v is string[] => Array.isArray(v) && v.every((s) => typeof s === "string");

/**
 * Parses a LessonBuildRequested body. Only the contract's fields survive, and each scene is rebuilt from its known fields,
 * so nothing the producer adds ever reaches the page.
 */
export function parseRequest(content: Buffer): LessonBuildRequested {
  let raw: unknown;
  try {
    raw = JSON.parse(content.toString("utf8"));
  } catch {
    throw new Unreportable("body is not JSON");
  }
  if (!isObject(raw)) throw new Unreportable("body is not an object");
  if (!nonEmpty(raw.buildId)) throw new Unreportable("buildId is missing");
  const buildId = raw.buildId;
  const bad: (why: string) => never = (why) => {
    throw new InvalidRequest(buildId, why);
  };

  for (const key of ["courseId", "lessonId"] as const) if (typeof raw[key] !== "string") bad(`${key} is missing`);
  if (!BUILD_KINDS.includes(raw.kind as BuildKind)) bad("kind is not READING_PDF, VIDEO, SLIDES or VOICE_SAMPLE");
  const kind = raw.kind as BuildKind;
  if (raw.language !== "vi" && raw.language !== "en") bad("language is not vi or en");
  if (typeof raw.lessonTitle !== "string" || raw.lessonTitle.length > MAX_TITLE) bad(`lessonTitle is missing or over ${MAX_TITLE} characters`);
  if (!Number.isInteger(raw.draftVersion) || (raw.draftVersion as number) < 1) bad("draftVersion is not a positive integer");
  if (raw.voice !== undefined && raw.voice !== null && typeof raw.voice !== "string") bad("voice is not a string");
  if (raw.voiceSampleKey !== undefined && raw.voiceSampleKey !== null && !nonEmpty(raw.voiceSampleKey)) bad("voiceSampleKey is not a non-empty string");
  if (!Array.isArray(raw.scenes) || raw.scenes.length < 1) bad("scenes is missing or empty");
  if ((raw.scenes as unknown[]).length > MAX_SCENES) bad(`scenes has more than ${MAX_SCENES} scenes`);
  const style = raw.style === undefined || raw.style === null ? raw.style : parseStyle(raw.style, bad);
  // a scene's page counts its cells on the grid of the lesson's set, so the style is read first
  const pageGrid = style?.layoutSet ? style.layoutSet.grid ?? LEGACY_GRID : FINE_GRID;
  const scenes = (raw.scenes as unknown[]).map((s, i) => parseScene(s, i, pageGrid, bad));

  if (!isObject(raw.outputKeys)) bad("outputKeys is missing");
  const keys: OutputKeys = {};
  for (const name of ["pdf", "video", "subtitles", "pptx", "audio"] as const) {
    const v = (raw.outputKeys as Record<string, unknown>)[name];
    if (v === undefined) continue;
    if (!nonEmpty(v)) bad(`outputKeys.${name} is not a non-empty string`);
    keys[name] = v as string;
  }
  for (const name of REQUIRED_KEYS[kind]) if (!keys[name]) bad(`outputKeys.${name} is missing for ${kind}`);

  return {
    buildId,
    courseId: raw.courseId as string,
    lessonId: raw.lessonId as string,
    kind,
    language: raw.language as "vi" | "en",
    voice: (raw.voice as string | null | undefined) ?? null,
    voiceSampleKey: (raw.voiceSampleKey as string | null | undefined) ?? null,
    lessonTitle: raw.lessonTitle as string,
    draftVersion: raw.draftVersion as number,
    ...(style !== undefined ? { style: style as LessonStyle | null } : {}),
    scenes,
    outputKeys: keys,
  };
}

/** The video composition joins `lines`, which the contract allows to be absent. */
export const withLines = (scene: LessonScene): LessonScene => ({ ...scene, lines: scene.lines ?? [] });

function parseScene(raw: unknown, index: number, pageGrid: LayoutGrid, bad: (why: string) => never): LessonScene {
  const at = `scenes[${index}]`;
  if (!isObject(raw)) return bad(`${at} is not an object`);
  if (!nonEmpty(raw.id)) bad(`${at}.id is missing`);
  if (!SCENE_KINDS.includes(raw.kind as never)) bad(`${at}.kind is not a scene kind`);
  if (typeof raw.heading !== "string") bad(`${at}.heading is missing`);
  if (typeof raw.narration !== "string") bad(`${at}.narration is missing`);
  const scene: LessonScene = { id: raw.id as string, kind: raw.kind as LessonScene["kind"], heading: raw.heading as string, narration: raw.narration as string };
  if (raw.lines !== undefined) {
    if (!isStrings(raw.lines)) bad(`${at}.lines is not a list of strings`);
    scene.lines = raw.lines as string[];
  } else scene.lines = []; // the contract allows no lines; the video composition reads them as a list
  if (raw.code !== undefined && raw.code !== null) {
    if (typeof raw.code !== "string") bad(`${at}.code is not a string`);
    scene.code = raw.code as string;
  } else if (raw.code === null) scene.code = null;
  if (raw.columns !== undefined && raw.columns !== null) {
    if (!Array.isArray(raw.columns)) bad(`${at}.columns is not a list`);
    scene.columns = (raw.columns as unknown[]).map((c, i): SceneColumn => {
      if (!isObject(c)) return bad(`${at}.columns[${i}] is not an object`);
      if (c.title !== undefined && typeof c.title !== "string") bad(`${at}.columns[${i}].title is not a string`);
      if (c.items !== undefined && !isStrings(c.items)) bad(`${at}.columns[${i}].items is not a list of strings`);
      const column: SceneColumn = {};
      if (c.title !== undefined) column.title = c.title as string;
      if (c.items !== undefined) column.items = c.items as string[];
      if (c.icon !== undefined && c.icon !== null) column.icon = iconId(c.icon, `${at}.columns[${i}].icon`, bad);
      else if (c.icon === null) column.icon = null;
      return column;
    });
  } else if (raw.columns === null) scene.columns = null;
  if (raw.seconds !== undefined) {
    if (!Number.isInteger(raw.seconds)) bad(`${at}.seconds is not an integer`);
    scene.seconds = raw.seconds as number;
  }
  if (raw.layout !== undefined && raw.layout !== null) {
    scene.layout = text(raw.layout, MAX_LAYOUT_LENGTH, `${at}.layout`, bad);
  } else if (raw.layout === null) scene.layout = null;
  if (raw.page !== undefined && raw.page !== null) scene.page = parseVariant(raw.page, `${at}.page`, new Set(), pageGrid, bad);
  else if (raw.page === null) scene.page = null;
  if (raw.illustration !== undefined && raw.illustration !== null) scene.illustration = parseIllustration(raw.illustration, `${at}.illustration`, bad);
  else if (raw.illustration === null) scene.illustration = null;
  if (raw.label !== undefined && raw.label !== null) scene.label = text(raw.label, MAX_LABEL_LENGTH, `${at}.label`, bad);
  else if (raw.label === null) scene.label = null;
  if (raw.icons !== undefined && raw.icons !== null) {
    if (!Array.isArray(raw.icons)) bad(`${at}.icons is not a list`);
    scene.icons = (raw.icons as unknown[]).map((v, i) => (v === null ? null : iconId(v, `${at}.icons[${i}]`, bad)));
  } else if (raw.icons === null) scene.icons = null;
  if (raw.cues !== undefined && raw.cues !== null) {
    if (!Array.isArray(raw.cues) || !raw.cues.every((c) => c === null || (Number.isInteger(c) && (c as number) >= 0))) bad(`${at}.cues is not a list of sentence indexes or null`);
    scene.cues = raw.cues as (number | null)[];
  } else if (raw.cues === null) scene.cues = null;
  if (raw.steps !== undefined && raw.steps !== null) {
    if (!Array.isArray(raw.steps) || raw.steps.length > MAX_STEPS) bad(`${at}.steps is not a list of at most ${MAX_STEPS} steps`);
    scene.steps = (raw.steps as unknown[]).map((st, i) => parseStep(st, `${at}.steps[${i}]`, bad));
  } else if (raw.steps === null) scene.steps = null;
  return scene;
}

const MAX_STEPS = 24;

/** An icon id is only a lookup key: one that is not in the icon packs is not drawn, so its form is not judged beyond its length. */
const iconId = (v: unknown, at: string, bad: (why: string) => never): string => text(v, MAX_ICON_LENGTH, at, bad);

function parseStep(raw: unknown, at: string, bad: (why: string) => never): CodeStep {
  if (!isObject(raw)) return bad(`${at} is not an object`);
  if (raw.action !== "type" && raw.action !== "focus") bad(`${at}.action is not type or focus`);
  if (!Number.isInteger(raw.line) || (raw.line as number) < 0) bad(`${at}.line is not a non-negative integer`);
  if (!Number.isInteger(raw.cue) || (raw.cue as number) < 0) bad(`${at}.cue is not a non-negative integer`);
  const step: CodeStep = { action: raw.action as CodeStep["action"], line: raw.line as number, cue: raw.cue as number };
  if (raw.text !== undefined) {
    if (typeof raw.text !== "string" || raw.text.length > 120) bad(`${at}.text is not a string of at most 120 characters`);
    step.text = raw.text as string;
  }
  if (raw.label !== undefined) {
    if (typeof raw.label !== "string" || raw.label.length > 40) bad(`${at}.label is not a string of at most 40 characters`);
    step.label = raw.label as string;
  }
  return step;
}

const COLOR = /^#[0-9A-Fa-f]{6}$/;
const color = (v: unknown, at: string, bad: (why: string) => never): string => (typeof v === "string" && COLOR.test(v) ? v : bad(`${at} is not a #RRGGBB colour`));
const oneOf = <T extends string>(v: unknown, list: readonly T[], at: string, bad: (why: string) => never): T => (list.includes(v as T) ? (v as T) : bad(`${at} is not one of ${list.join(", ")}`));
const text = (v: unknown, max: number, at: string, bad: (why: string) => never): string => (typeof v === "string" && v.length <= max ? v : bad(`${at} is not a string of at most ${max} characters`));
const fraction = (v: unknown, at: string, bad: (why: string) => never): number => (typeof v === "number" && v >= 0 && v <= 1 ? v : bad(`${at} is not a number from 0 to 1`));
const index = (v: unknown, at: string, bad: (why: string) => never): number => (Number.isInteger(v) && (v as number) >= 0 ? (v as number) : bad(`${at} is not a non-negative integer`));
const object = (v: unknown, at: string, bad: (why: string) => never): Record<string, unknown> => (isObject(v) ? v : bad(`${at} is not an object`));

/**
 * The style as contracts/lesson-style/style-spec.schema.json describes it, rebuilt from its known fields only (BR-AIS-06):
 * data from a closed catalogue, so nothing a producer adds ever reaches the page.
 */
export function parseStyle(raw: unknown, bad: (why: string) => never): LessonStyle {
  const at = "style";
  const s = object(raw, at, bad);
  if (s.version !== 1) bad(`${at}.version is not 1`);
  if (s.family !== "A") bad(`${at}.family is not A`);
  const name = text(s.name, 60, `${at}.name`, bad);
  if (name.length < 1) bad(`${at}.name is empty`);
  const palette = object(s.palette, `${at}.palette`, bad);
  const colors = Object.fromEntries(STYLE_PALETTE_KEYS.map((k) => [k, color(palette[k], `${at}.palette.${k}`, bad)])) as LessonStyle["palette"];
  if (typeof s.corner !== "number" || s.corner < 0.3 || s.corner > 1.5) bad(`${at}.corner is not a number from 0.3 to 1.5`);
  const layouts = object(s.layouts, `${at}.layouts`, bad);
  const style: LessonStyle = {
    version: 1,
    family: "A",
    name,
    palette: colors,
    font: oneOf(s.font, FONT_IDS, `${at}.font`, bad),
    corner: s.corner as number,
    backdrop: oneOf(s.backdrop, ["dots", "grid", "glow", "paper", "none"] as const, `${at}.backdrop`, bad),
    layouts: {
      title: oneOf(layouts.title, ["split", "centred"] as const, `${at}.layouts.title`, bad),
      bullets: oneOf(layouts.bullets, ["list", "spotlight"] as const, `${at}.layouts.bullets`, bad),
      code: oneOf(layouts.code, ["wide", "beside"] as const, `${at}.layouts.code`, bad),
      compare: oneOf(layouts.compare, ["columns", "table"] as const, `${at}.layouts.compare`, bad),
      takeaway: oneOf(layouts.takeaway, ["card", "tiles"] as const, `${at}.layouts.takeaway`, bad),
    },
  };
  if (s.logo !== undefined && s.logo !== null) {
    const logo = object(s.logo, `${at}.logo`, bad);
    style.logo = {};
    for (const side of ["light", "dark"] as const) if (logo[side] !== undefined) style.logo[side] = text(logo[side], 300, `${at}.logo.${side}`, bad);
  } else if (s.logo === null) style.logo = null;
  if (s.template !== undefined && s.template !== null) style.template = parseTemplate(s.template, bad);
  else if (s.template === null) style.template = null;
  if (s.layoutSet !== undefined && s.layoutSet !== null) style.layoutSet = parseLayoutSet(s.layoutSet, bad);
  else if (s.layoutSet === null) style.layoutSet = null;
  if (s.icons !== undefined && s.icons !== null) {
    const icons = object(s.icons, `${at}.icons`, bad);
    if (typeof icons.enabled !== "boolean") bad(`${at}.icons.enabled is not a boolean`);
    style.icons = { enabled: icons.enabled as boolean };
  } else if (s.icons === null) style.icons = null;
  if (s.artDirection !== undefined && s.artDirection !== null) style.artDirection = parseArtDirection(s.artDirection, bad);
  else if (s.artDirection === null) style.artDirection = null;
  return style;
}

const VARIANT_ID = /^[a-z][a-z0-9-]{1,30}$/;
const FAMILY_A_NAMES: readonly string[] = Object.values(FAMILY_A_LAYOUTS).flat();
const MAX_REGIONS = 10;
const MAX_DECOR = 8;
const MAX_ROTATE = 12;
const MAX_DECOR_ROTATE = 45;
const POINTS = /^[0-9. ,]+$/;
const PATH_DATA = /^[MLHVCSQTAZmlhvcsqtaz0-9 ,.\-]+$/;
const FINE_POINTS = /^[0-9. ,\-]+$/;

/** A rectangle on the set's page grid, whole cells, counted from 1 and inside the grid; a bleeding shape starts inside it and may run past its far edges. */
function parseCell(raw: unknown, at: string, grid: LayoutGrid, bad: (why: string) => never, bleed = false): GridCell {
  const c = object(raw, at, bad);
  const whole = (key: "col" | "row" | "colSpan" | "rowSpan", max: number): number => {
    const v = c[key];
    return Number.isInteger(v) && (v as number) >= 1 && (v as number) <= max ? (v as number) : bad(`${at}.${key} is not an integer from 1 to ${max}`);
  };
  const cell: GridCell = { col: whole("col", grid.cols), row: whole("row", grid.rows), colSpan: whole("colSpan", grid.cols), rowSpan: whole("rowSpan", grid.rows) };
  if (!bleed && cell.col + cell.colSpan - 1 > grid.cols) bad(`${at} runs past column ${grid.cols}`);
  if (!bleed && cell.row + cell.rowSpan - 1 > grid.rows) bad(`${at} runs past row ${grid.rows}`);
  return cell;
}

const range = (v: unknown, min: number, max: number, at: string, bad: (why: string) => never): number =>
  typeof v === "number" && Number.isFinite(v) && v >= min && v <= max ? v : bad(`${at} is not a number from ${min} to ${max}`);

function parseItems(raw: unknown, at: string, bad: (why: string) => never): LayoutItems {
  const i = object(raw, at, bad);
  const items: LayoutItems = { flow: oneOf(i.flow, FLOWS, `${at}.flow`, bad) };
  if (i.columns !== undefined) {
    if (!Number.isInteger(i.columns) || (i.columns as number) < 1 || (i.columns as number) > 4) bad(`${at}.columns is not an integer from 1 to 4`);
    items.columns = i.columns as number;
  }
  if (i.marker !== undefined) items.marker = oneOf(i.marker, MARKERS, `${at}.marker`, bad);
  if (i.surface !== undefined) items.surface = oneOf(i.surface, SURFACES, `${at}.surface`, bad);
  if (i.gap !== undefined) items.gap = oneOf(i.gap, GAPS, `${at}.gap`, bad);
  return items;
}

function parseRegion(raw: unknown, at: string, grid: LayoutGrid, bad: (why: string) => never): LayoutRegion {
  const r = object(raw, at, bad);
  const region: LayoutRegion = { role: oneOf(r.role, REGION_ROLES, `${at}.role`, bad), at: parseCell(r.at, `${at}.at`, grid, bad) };
  if (r.step !== undefined) region.step = oneOf(r.step, TYPE_STEPS, `${at}.step`, bad);
  if (r.align !== undefined) region.align = oneOf(r.align, ALIGNS, `${at}.align`, bad);
  if (r.valign !== undefined) region.valign = oneOf(r.valign, ALIGNS, `${at}.valign`, bad);
  if (r.surface !== undefined) region.surface = oneOf(r.surface, SURFACES, `${at}.surface`, bad);
  if (r.tone !== undefined) region.tone = oneOf(r.tone, TONES, `${at}.tone`, bad);
  if (r.items !== undefined) region.items = parseItems(r.items, `${at}.items`, bad);
  if (r.layer !== undefined) {
    if (!Number.isInteger(r.layer) || (r.layer as number) < 0 || (r.layer as number) > 5) bad(`${at}.layer is not an integer from 0 to 5`);
    region.layer = r.layer as number;
  }
  if (r.rotate !== undefined) region.rotate = range(r.rotate, -MAX_ROTATE, MAX_ROTATE, `${at}.rotate`, bad);
  if (r.emphasis !== undefined) region.emphasis = oneOf(r.emphasis, EMPHASES, `${at}.emphasis`, bad);
  return region;
}

function parseDecor(raw: unknown, at: string, grid: LayoutGrid, bad: (why: string) => never): LayoutDecor {
  const d = object(raw, at, bad);
  const decor: LayoutDecor = { shape: oneOf(d.shape, DECOR_SHAPES, `${at}.shape`, bad), at: parseCell(d.at, `${at}.at`, grid, bad, d.bleed === true) };
  // a motif keeps its own roles and takes no fill
  if (decor.shape !== "motif" || d.fill !== undefined) decor.fill = oneOf(d.fill, DECOR_FILLS, `${at}.fill`, bad);
  if (d.bleed !== undefined) {
    if (typeof d.bleed !== "boolean") bad(`${at}.bleed is not a boolean`);
    decor.bleed = d.bleed as boolean;
  }
  if (d.opacity !== undefined) {
    if (typeof d.opacity !== "number" || d.opacity < 0.05 || d.opacity > 1) bad(`${at}.opacity is not a number from 0.05 to 1`);
    decor.opacity = d.opacity as number;
  }
  if (decor.shape === "polygon") {
    // at least three x,y pairs of numbers from 0 to 100
    const points = d.points;
    if (typeof points !== "string" || points.length > 300 || !POINTS.test(points)) bad(`${at}.points is not a string of at most 300 characters of digits, dots, spaces and commas`);
    const numbers = (points as string).trim().split(/[\s,]+/).map(Number);
    if (numbers.length < 6 || numbers.length % 2 !== 0 || numbers.some((n) => !Number.isFinite(n) || n < 0 || n > 100)) bad(`${at}.points is not three or more x,y pairs from 0 to 100`);
    decor.points = points as string;
  } else if (decor.shape === "path") {
    const path = d.d;
    if (typeof path !== "string" || path.length < 1 || path.length > 600 || !PATH_DATA.test(path)) bad(`${at}.d is not SVG path data of at most 600 characters`);
    if (!/^\s*[Mm]/.test(path as string)) bad(`${at}.d does not start with a move command`);
    decor.d = path as string;
  }
  if (decor.shape === "glyph") {
    const g = object(d.glyph, `${at}.glyph`, bad);
    decor.glyph = { source: oneOf(g.source, GLYPH_SOURCES, `${at}.glyph.source`, bad) };
    if (g.text !== undefined) decor.glyph.text = text(g.text, 3, `${at}.glyph.text`, bad);
    if (decor.glyph.source === "literal" && !decor.glyph.text) bad(`${at}.glyph.text is empty for a literal glyph`);
  }
  if (d.pattern !== undefined) {
    if (decor.shape !== "rect" && decor.shape !== "band" && decor.shape !== "polygon") bad(`${at}.pattern is only for a rect, band or polygon`);
    const p = object(d.pattern, `${at}.pattern`, bad);
    decor.pattern = { kind: oneOf(p.kind, PATTERN_KINDS, `${at}.pattern.kind`, bad) };
    if (p.scale !== undefined) {
      if (!Number.isInteger(p.scale) || (p.scale as number) < 1 || (p.scale as number) > 4) bad(`${at}.pattern.scale is not an integer from 1 to 4`);
      decor.pattern.scale = p.scale as number;
    }
  }
  if (d.gradient !== undefined) {
    const g = object(d.gradient, `${at}.gradient`, bad);
    decor.gradient = { to: oneOf(g.to, GRADIENT_TARGETS, `${at}.gradient.to`, bad) };
    if (g.angle !== undefined) decor.gradient.angle = range(g.angle, 0, 360, `${at}.gradient.angle`, bad);
  }
  if (d.rotate !== undefined) decor.rotate = range(d.rotate, -MAX_DECOR_ROTATE, MAX_DECOR_ROTATE, `${at}.rotate`, bad);
  return decor;
}

/** A variant: a set's, or a scene's page. Its id is a lower-case word, unique in `seen`, never a family-A name or `slot-N`. */
function parseVariant(raw: unknown, at: string, seen: Set<string>, grid: LayoutGrid, bad: (why: string) => never): LayoutVariant {
  const v = object(raw, at, bad);
  if (typeof v.id !== "string" || !VARIANT_ID.test(v.id)) bad(`${at}.id is not a lower-case id of 2 to 31 characters`);
  const id = v.id as string;
  if (FAMILY_A_NAMES.includes(id)) bad(`${at}.id is a family A variant name`);
  if (SLOT.test(id)) bad(`${at}.id looks like a slot (slot-N)`);
  if (seen.has(id)) bad(`${at}.id is used twice in the set`);
  seen.add(id);
  const name = text(v.name, 40, `${at}.name`, bad);
  if (name.length < 1) bad(`${at}.name is empty`);
  if (!Array.isArray(v.regions) || v.regions.length < 1 || v.regions.length > MAX_REGIONS) bad(`${at}.regions is not a list of 1 to ${MAX_REGIONS} regions`);
  const variant: LayoutVariant = { id, name, regions: (v.regions as unknown[]).map((r, i) => parseRegion(r, `${at}.regions[${i}]`, grid, bad)) };
  if (v.background !== undefined) variant.background = oneOf(v.background, PAGE_BACKGROUNDS, `${at}.background`, bad);
  if (v.decor !== undefined) {
    if (!Array.isArray(v.decor) || v.decor.length > MAX_DECOR) bad(`${at}.decor is not a list of at most ${MAX_DECOR} shapes`);
    variant.decor = (v.decor as unknown[]).map((d, i) => parseDecor(d, `${at}.decor[${i}]`, grid, bad));
  }
  if (v.useWhen !== undefined) {
    const useWhen = text(v.useWhen, 120, `${at}.useWhen`, bad);
    if (useWhen.length < 1) bad(`${at}.useWhen is empty`);
    variant.useWhen = useWhen;
  }
  return variant;
}

/** `style.layoutSet`: the grid, and the regions, decor and ids of 1 to 6 variants per scene kind, all inside that grid. */
function parseLayoutSet(raw: unknown, bad: (why: string) => never): LayoutSet {
  const at = "style.layoutSet";
  const l = object(raw, at, bad);
  const id = text(l.id, 36, `${at}.id`, bad);
  const name = text(l.name, 60, `${at}.name`, bad);
  if (name.length < 1) bad(`${at}.name is empty`);
  let grid: LayoutGrid | undefined;
  if (l.grid !== undefined) {
    const g = object(l.grid, `${at}.grid`, bad);
    grid = { cols: oneOf(String(g.cols), ["12", "24"], `${at}.grid.cols`, bad) === "12" ? 12 : 24, rows: oneOf(String(g.rows), ["6", "12"], `${at}.grid.rows`, bad) === "6" ? 6 : 12 };
  }
  const variants = object(l.variants, `${at}.variants`, bad);
  const seen = new Set<string>();
  const byKind = Object.fromEntries(
    SCENE_KINDS.map((kind: SceneKind) => {
      const list = variants[kind];
      if (!Array.isArray(list) || list.length < 1 || list.length > 6) bad(`${at}.variants.${kind} is not a list of 1 to 6 variants`);
      return [kind, (list as unknown[]).map((v, i) => parseVariant(v, `${at}.variants.${kind}[${i}]`, seen, grid ?? LEGACY_GRID, bad))];
    }),
  ) as LayoutSet["variants"];
  return { id, name, ...(grid ? { grid } : {}), variants: byKind };
}

const ILLUSTRATION_NUMBERS = ["cx", "cy", "x", "y", "x1", "y1", "x2", "y2"] as const;
const ILLUSTRATION_SIZES = ["r", "rx", "ry", "width", "height"] as const;

/** A scene's illustration (illustration.schema.json): node data with palette roles for paint, at most 80 nodes; unknown attributes are dropped. */
function parseIllustration(raw: unknown, at: string, bad: (why: string) => never): Illustration {
  const i = object(raw, at, bad);
  if (!Array.isArray(i.nodes) || i.nodes.length < 1 || i.nodes.length > MAX_ILLUSTRATION_NODES) bad(`${at}.nodes is not a list of 1 to ${MAX_ILLUSTRATION_NODES} nodes`);
  const nodes = (i.nodes as unknown[]).map((n, k): Illustration["nodes"][number] => {
    const p = `${at}.nodes[${k}]`;
    if (!Array.isArray(n) || n.length !== 2) return bad(`${p} is not a [tag, attributes] pair`);
    const tag = oneOf(n[0], ILLUSTRATION_TAGS, `${p}[0]`, bad);
    const a = object(n[1], `${p}[1]`, bad);
    const attrs: IllustrationAttrs = {};
    for (const key of ILLUSTRATION_NUMBERS) if (a[key] !== undefined) attrs[key] = range(a[key], -1e4, 1e4, `${p}.${key}`, bad);
    for (const key of ILLUSTRATION_SIZES) if (a[key] !== undefined) attrs[key] = range(a[key], 0, 1e4, `${p}.${key}`, bad);
    if (a.d !== undefined) {
      if (typeof a.d !== "string" || a.d.length > 800 || !PATH_DATA.test(a.d)) bad(`${p}.d is not SVG path data of at most 800 characters`);
      attrs.d = a.d as string;
    }
    if (a.points !== undefined) {
      if (typeof a.points !== "string" || a.points.length > 400 || !FINE_POINTS.test(a.points)) bad(`${p}.points is not a string of at most 400 characters of digits, dots, spaces, commas and minus signs`);
      attrs.points = a.points as string;
    }
    for (const key of ["fill", "stroke"] as const) if (a[key] !== undefined) attrs[key] = oneOf(a[key], ILLUSTRATION_ROLES, `${p}.${key}`, bad);
    if (a.strokeWidth !== undefined) attrs.strokeWidth = range(a.strokeWidth, 0.25, 6, `${p}.strokeWidth`, bad);
    if (a.opacity !== undefined) attrs.opacity = range(a.opacity, 0.1, 1, `${p}.opacity`, bad);
    if (a.round !== undefined) {
      if (typeof a.round !== "boolean") bad(`${p}.round is not a boolean`);
      attrs.round = a.round as boolean;
    }
    return [tag, attrs];
  });
  const art: Illustration = { nodes };
  if (i.idea !== undefined) art.idea = text(i.idea, 120, `${at}.idea`, bad);
  if (i.aspect !== undefined) art.aspect = range(i.aspect, 0.5, 2.5, `${at}.aspect`, bad);
  return art;
}

const COMPONENT_ID = /^[a-z][a-z0-9-]{0,30}$/;

/**
 * `artDirection.components`: the id picked for each part. An id the library does not know is not an error (BR-AIS-42): the part draws its
 * default, so a style saved by a newer cinx-web still builds. Only the five known parts and well-formed id strings are kept.
 */
function parseComponents(raw: unknown): ComponentChoice | undefined {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return undefined;
  const picked = raw as Record<string, unknown>;
  const out: ComponentChoice = {};
  for (const part of COMPONENT_PARTS) if (typeof picked[part] === "string" && COMPONENT_ID.test(picked[part])) out[part] = picked[part];
  return Object.keys(out).length ? out : undefined;
}

/** `style.artDirection`: the concept and notes, and the course motif as an illustration; unknown fields are dropped. */
function parseArtDirection(raw: unknown, bad: (why: string) => never): ArtDirection {
  const at = "style.artDirection";
  const a = object(raw, at, bad);
  const concept = text(a.concept, 160, `${at}.concept`, bad);
  if (concept.length < 1) bad(`${at}.concept is empty`);
  const art: ArtDirection = { concept };
  if (a.type !== undefined) art.type = text(a.type, 160, `${at}.type`, bad);
  if (a.colour !== undefined) art.colour = text(a.colour, 160, `${at}.colour`, bad);
  if (a.avoid !== undefined) {
    if (!Array.isArray(a.avoid) || a.avoid.length > 3) bad(`${at}.avoid is not a list of at most 3 lines`);
    art.avoid = (a.avoid as unknown[]).map((line, i) => {
      const t = text(line, 80, `${at}.avoid[${i}]`, bad);
      return t.length ? t : bad(`${at}.avoid[${i}] is empty`);
    });
  }
  if (a.motif !== undefined) art.motif = parseIllustration(a.motif, `${at}.motif`, bad);
  const components = parseComponents(a.components);
  if (components) art.components = components;
  return art;
}

function parseBox(raw: unknown, at: string, bad: (why: string) => never): Box {
  const b = object(raw, at, bad);
  return { x: fraction(b.x, `${at}.x`, bad), y: fraction(b.y, `${at}.y`, bad), w: fraction(b.w, `${at}.w`, bad), h: fraction(b.h, `${at}.h`, bad) };
}

function parseTemplate(raw: unknown, bad: (why: string) => never): StyleTemplate {
  const at = "style.template";
  const t = object(raw, at, bad);
  const templateId = text(t.templateId, 36, `${at}.templateId`, bad);
  if (typeof t.aspect !== "number" || t.aspect < 1 || t.aspect > 2.5) bad(`${at}.aspect is not a number from 1 to 2.5`);
  if (!Array.isArray(t.layouts) || t.layouts.length < 1 || t.layouts.length > 30) bad(`${at}.layouts is not a list of 1 to 30 layouts`);
  const layouts = (t.layouts as unknown[]).map((l, i): TemplateLayout => parseTemplateLayout(l, `${at}.layouts[${i}]`, bad));
  const m = object(t.mapping, `${at}.mapping`, bad);
  const mapping = Object.fromEntries(MAPPED_KINDS.map((k) => [k, index(m[k], `${at}.mapping.${k}`, bad)])) as TemplateMapping;
  const template: StyleTemplate = { templateId, aspect: t.aspect as number, layouts, mapping };
  if (t.sourceKey !== undefined) template.sourceKey = text(t.sourceKey, 300, `${at}.sourceKey`, bad);
  return template;
}

function parseTemplateLayout(raw: unknown, at: string, bad: (why: string) => never): TemplateLayout {
  const l = object(raw, at, bad);
  if (!Array.isArray(l.texts) || l.texts.length > 12) bad(`${at}.texts is not a list of at most 12`);
  if (!Array.isArray(l.shapes) || l.shapes.length > 40) bad(`${at}.shapes is not a list of at most 40`);
  const layout: TemplateLayout = {
    index: index(l.index, `${at}.index`, bad),
    name: text(l.name, 120, `${at}.name`, bad),
    texts: (l.texts as unknown[]).map((x, i): TemplateText => {
      const p = `${at}.texts[${i}]`;
      const t = object(x, p, bad);
      const out: TemplateText = { role: oneOf(t.role, ["title", "subtitle", "body", "footer", "slideNumber"] as const, `${p}.role`, bad), box: parseBox(t.box, `${p}.box`, bad) };
      if (t.font !== undefined) out.font = oneOf(t.font, FONT_IDS, `${p}.font`, bad);
      if (t.size !== undefined) {
        if (typeof t.size !== "number" || t.size < 0.01 || t.size > 0.2) bad(`${p}.size is not a number from 0.01 to 0.2`);
        out.size = t.size as number;
      }
      if (t.color !== undefined) out.color = color(t.color, `${p}.color`, bad);
      if (t.bold !== undefined) {
        if (typeof t.bold !== "boolean") bad(`${p}.bold is not a boolean`);
        out.bold = t.bold as boolean;
      }
      if (t.align !== undefined) out.align = oneOf(t.align, ["left", "center", "right"] as const, `${p}.align`, bad);
      return out;
    }),
    shapes: (l.shapes as unknown[]).map((x, i): TemplateShape => {
      const p = `${at}.shapes[${i}]`;
      const sh = object(x, p, bad);
      const out: TemplateShape = { type: oneOf(sh.type, ["rect", "roundRect", "ellipse", "line", "image"] as const, `${p}.type`, bad), box: parseBox(sh.box, `${p}.box`, bad) };
      if (sh.fill !== undefined) out.fill = color(sh.fill, `${p}.fill`, bad);
      if (sh.stroke !== undefined) out.stroke = color(sh.stroke, `${p}.stroke`, bad);
      if (sh.imageKey !== undefined) out.imageKey = text(sh.imageKey, 300, `${p}.imageKey`, bad);
      return out;
    }),
  };
  if (l.background !== undefined && l.background !== null) {
    const b = object(l.background, `${at}.background`, bad);
    layout.background = {};
    if (b.color !== undefined) layout.background.color = color(b.color, `${at}.background.color`, bad);
    if (b.imageKey !== undefined) layout.background.imageKey = text(b.imageKey, 300, `${at}.background.imageKey`, bad);
  } else if (l.background === null) layout.background = null;
  return layout;
}
