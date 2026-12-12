/** Shapes of contracts/asyncapi/cinx-events.yaml: LessonBuildRequestedPayload, LessonScene, LessonBuildCompleted/FailedPayload. */

export const BUILD_KINDS = ["READING_PDF", "VIDEO", "SLIDES", "VOICE_SAMPLE"] as const;
export type BuildKind = (typeof BUILD_KINDS)[number];

export const SCENE_KINDS = ["title", "bullets", "code", "compare", "takeaway"] as const;
export type SceneKind = (typeof SCENE_KINDS)[number];

export interface SceneColumn {
  title?: string;
  items?: string[];
  /** An icon id `pack:name` from contracts/lesson-style/icons (BR-AIS-26); an unknown id is not drawn. */
  icon?: string | null;
}

/** The family-A variant names, per kind, in the order the layout resolution rule counts them (`src/style/layout-resolve.ts`). */
export const FAMILY_A_LAYOUTS = {
  title: ["split", "centred"],
  bullets: ["list", "spotlight"],
  code: ["wide", "beside"],
  compare: ["columns", "table"],
  takeaway: ["card", "tiles"],
} as const satisfies Record<SceneKind, readonly string[]>;
export const SCENE_LAYOUTS = Object.values(FAMILY_A_LAYOUTS).flat();
export type SceneLayout = (typeof SCENE_LAYOUTS)[number];
export const MAX_LAYOUT_LENGTH = 40;
export const MAX_ICON_LENGTH = 80;
export const MAX_LABEL_LENGTH = 24;

/** contracts/lesson-style/illustration.schema.json: SVG node data in a 0-100 box, palette roles only, never markup. */
export const ILLUSTRATION_TAGS = ["path", "circle", "rect", "line", "polyline", "polygon", "ellipse"] as const;
export const ILLUSTRATION_ROLES = ["none", "brand", "accent", "soft", "deep", "surface", "line", "ink", "muted"] as const;
export const MAX_ILLUSTRATION_NODES = 80;
export type IllustrationTag = (typeof ILLUSTRATION_TAGS)[number];
export type IllustrationAttrs = Record<string, number | string | boolean>;
export interface Illustration {
  idea?: string;
  /** Width over height of its box, 0.5 to 2.5; 1 when absent. */
  aspect?: number;
  nodes: [IllustrationTag, IllustrationAttrs][];
}

/** A code scene's step (BR-AIS-16): type a line, or highlight part of it, on the narration sentence `cue`. No code is run. */
export interface CodeStep {
  action: "type" | "focus";
  line: number;
  text?: string;
  label?: string;
  cue: number;
}

export interface LessonScene {
  id: string;
  kind: SceneKind;
  heading: string;
  lines?: string[];
  code?: string | null;
  columns?: SceneColumn[] | null;
  narration: string;
  seconds?: number;
  /**
   * The variant of its kind this scene uses (BR-AIS-18, 30): `slot-N`, a family-A name (read as a slot) or a variant id of the
   * applying layout set, at most 40 characters. How it is resolved: `resolveScene` in `src/style/layout-resolve.ts`.
   */
  layout?: string | null;
  /** A page CozX drew for this scene alone (BR-AIS-29): one layout variant that wins over every layout set. */
  page?: LayoutVariant | null;
  /** The scene's illustration (BR-AIS-31), drawn where the resolved variant has an `illustration` region. */
  illustration?: Illustration | null;
  /** A short tag (at most 24 characters) shown where the resolved variant has a `label` region. */
  label?: string | null;
  /** One per item of `lines`: an icon id `pack:name`, or null (BR-AIS-26, 28). */
  icons?: (string | null)[] | null;
  /** One per item of `lines`: the narration sentence that speaks it, or null to show it at the scene's start (BR-AIS-15). */
  cues?: (number | null)[] | null;
  steps?: CodeStep[] | null;
}

export const FONT_IDS = ["jakarta", "bevietnam", "noto-sans", "noto-serif"] as const;
export type FontId = (typeof FONT_IDS)[number];

/** A rectangle as fractions of the slide's width and height. */
export interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

export interface TemplateText {
  role: "title" | "subtitle" | "body" | "footer" | "slideNumber";
  box: Box;
  font?: FontId;
  /** A fraction of the slide's height. */
  size?: number;
  color?: string;
  bold?: boolean;
  align?: "left" | "center" | "right";
}

export interface TemplateShape {
  type: "rect" | "roundRect" | "ellipse" | "line" | "image";
  box: Box;
  fill?: string;
  stroke?: string;
  imageKey?: string;
}

export interface TemplateLayout {
  index: number;
  name: string;
  background?: { color?: string; imageKey?: string } | null;
  texts: TemplateText[];
  shapes: TemplateShape[];
}

export const MAPPED_KINDS = ["title", "bullets", "code", "compare", "takeaway"] as const;
export type TemplateMapping = Record<(typeof MAPPED_KINDS)[number], number>;

export interface StyleTemplate {
  templateId: string;
  aspect: number;
  layouts: TemplateLayout[];
  mapping: TemplateMapping;
  /** The uploaded .pptx/.potx: the slides PPTX is built on its master. */
  sourceKey?: string;
}

export type PaletteKey = (typeof STYLE_PALETTE_KEYS)[number];

/** A rectangle on the set's page grid (24 by 12, or 12 by 6 when the set has no `grid`) inside the safe margins, counted from 1. */
export interface GridCell {
  col: number;
  row: number;
  colSpan: number;
  rowSpan: number;
}

export const REGION_ROLES = ["heading", "subtitle", "lines", "code", "notice", "columns", "logo", "illustration", "quote", "label"] as const;
export const TYPE_STEPS = ["display", "h1", "h2", "body", "caption"] as const;
export const ALIGNS = ["start", "center", "end"] as const;
export const TONES = ["default", "brand", "muted"] as const;
export const SURFACES = ["none", "card", "tint", "outline", "brand", "deep", "accent"] as const;
export const FLOWS = ["stack", "grid"] as const;
export const MARKERS = ["none", "number", "dot", "icon"] as const;
export const GAPS = ["tight", "normal", "loose"] as const;
export const PAGE_BACKGROUNDS = ["bg", "surface", "soft", "brand", "deep"] as const;
export const DECOR_SHAPES = ["rect", "circle", "line", "band", "polygon", "path", "glyph", "motif"] as const;
export const GLYPH_SOURCES = ["sceneNumber", "headingWord", "literal"] as const;
export const PATTERN_KINDS = ["grid", "dots", "stripes", "diagonal"] as const;
export const EMPHASES = ["frame", "selected", "underline"] as const;
export const GRADIENT_TARGETS = ["brand", "accent", "soft", "line", "deep", "surface", "bg"] as const;
export const DECOR_FILLS = ["brand", "accent", "soft", "line", "deep", "surface"] as const;

export type RegionRole = (typeof REGION_ROLES)[number];
export type TypeStep = (typeof TYPE_STEPS)[number];
export type Align = (typeof ALIGNS)[number];
export type Surface = (typeof SURFACES)[number];
export type PageBackground = (typeof PAGE_BACKGROUNDS)[number];

export interface LayoutItems {
  flow: (typeof FLOWS)[number];
  /** grid only, 1 to 4. */
  columns?: number;
  marker?: (typeof MARKERS)[number];
  surface?: Surface;
  gap?: (typeof GAPS)[number];
}

export interface LayoutRegion {
  role: RegionRole;
  at: GridCell;
  step?: TypeStep;
  align?: Align;
  valign?: Align;
  surface?: Surface;
  tone?: (typeof TONES)[number];
  items?: LayoutItems;
  /** Stacking order 0 to 5, higher on top; decor sits under every region. */
  layer?: number;
  /** Degrees, -12 to 12, around the region's centre. */
  rotate?: number;
  /** Marks the region as the page's focal point, in the accent role (BR-AIS-36). */
  emphasis?: (typeof EMPHASES)[number];
}

/** decor `glyph`: large type used as a shape; `text` (at most three characters) only for `literal`. */
export interface DecorGlyph {
  source: (typeof GLYPH_SOURCES)[number];
  text?: string;
}

/** rect, band, polygon: a repeating pattern in the fill role instead of a flat fill; `scale` 1 fine to 4 coarse, 2 when absent. */
export interface DecorPattern {
  kind: (typeof PATTERN_KINDS)[number];
  scale?: number;
}

export interface LayoutDecor {
  shape: (typeof DECOR_SHAPES)[number];
  at: GridCell;
  bleed?: boolean;
  /** Absent only on a `motif`, which keeps its own roles. */
  fill?: (typeof DECOR_FILLS)[number];
  opacity?: number;
  glyph?: DecorGlyph;
  pattern?: DecorPattern;
  /** polygon: "x,y x,y ..." in the shape's own 0-100 box. */
  points?: string;
  /** path: SVG path data in the shape's own 0-100 box. */
  d?: string;
  /** A linear gradient from `fill` to another palette role; angle in degrees, CSS convention. */
  gradient?: { to: (typeof GRADIENT_TARGETS)[number]; angle?: number };
  /** Degrees, -45 to 45. */
  rotate?: number;
}

export interface LayoutVariant {
  id: string;
  name: string;
  background?: PageBackground;
  regions: LayoutRegion[];
  decor?: LayoutDecor[];
  /** One line saying when a scene suits this variant; read by the scene writer, not by the renderer. */
  useWhen?: string;
}

export interface LayoutGrid {
  cols: 12 | 24;
  rows: 6 | 12;
}

/** One to six variants per scene kind (BR-AIS-21), drawn by `style.layoutSet` instead of family A. */
export interface LayoutSet {
  id: string;
  name: string;
  /** The page grid the cells count on; absent means 12 by 6, as sets made before the 24 by 12 grid. */
  grid?: LayoutGrid;
  variants: Record<SceneKind, LayoutVariant[]>;
}

export const STYLE_PALETTE_KEYS = ["bg", "ink", "muted", "brand", "deep", "soft", "accent", "accentInk", "surface", "line", "codeBg", "keyword", "string", "number"] as const;

/** style-spec.schema.json › artDirection.components: one id per page part, from contracts/lesson-style/components.json. An unknown id is kept as it came and draws the part's default. */
export const COMPONENT_PARTS = ["frame", "code", "card", "list", "heading"] as const;
export type ComponentPart = (typeof COMPONENT_PARTS)[number];
export type ComponentChoice = Partial<Record<ComponentPart, string>>;

/** style-spec.schema.json › artDirection: the idea every layout set of a course follows; the renderer draws `motif` and `components`. */
export interface ArtDirection {
  concept: string;
  type?: string;
  colour?: string;
  avoid?: string[];
  motif?: Illustration;
  components?: ComponentChoice;
}

/** contracts/lesson-style/style-spec.schema.json. Image fields hold bucket keys; the page gets worker URLs in their place. */
export interface LessonStyle {
  version: 1;
  family: "A";
  name: string;
  logo?: { light?: string; dark?: string } | null;
  palette: Record<(typeof STYLE_PALETTE_KEYS)[number], string>;
  font: FontId;
  corner: number;
  backdrop: "dots" | "grid" | "glow" | "paper" | "none";
  layouts: { title: "split" | "centred"; bullets: "list" | "spotlight"; code: "wide" | "beside"; compare: "columns" | "table"; takeaway: "card" | "tiles" };
  template?: StyleTemplate | null;
  /** A layout set CozX made for the course (UC-AIS-07); ignored when `template` is set. */
  layoutSet?: LayoutSet | null;
  /** Icons on lines and columns (BR-AIS-28); absent means enabled. */
  icons?: { enabled: boolean } | null;
  /** The course's art direction; absent on styles made before it. */
  artDirection?: ArtDirection | null;
}

export interface OutputKeys {
  pdf?: string;
  video?: string;
  subtitles?: string;
  pptx?: string;
  /** VOICE_SAMPLE only. */
  audio?: string;
}

export interface LessonBuildRequested {
  buildId: string;
  courseId: string;
  lessonId: string;
  kind: BuildKind;
  language: "vi" | "en";
  /** A preset voice id, or "own" (then `voiceSampleKey` is set); VIDEO and VOICE_SAMPLE only. */
  voice?: string | null;
  /** Object key of the instructor's recorded sample; used only when `voice` is "own". */
  voiceSampleKey?: string | null;
  lessonTitle: string;
  draftVersion: number;
  /** The course's style at export; absent or null draws the Cinx default. */
  style?: LessonStyle | null;
  scenes: LessonScene[];
  outputKeys: OutputKeys;
}

export interface BuildFile {
  role: "pdf" | "video" | "subtitles" | "pptx" | "audio";
  key: string;
  contentType: string;
  bytes: number;
}

export interface LessonBuildCompleted {
  buildId: string;
  files: BuildFile[];
  /** The measured length of the video (VIDEO) or the spoken sample (VOICE_SAMPLE). */
  durationSeconds?: number;
  pages?: number;
  rendererVersion: string;
}

export const FAILURE_CODES = ["CANCELLED", "INVALID_REQUEST", "RENDER_FAILED", "UPLOAD_FAILED"] as const;
export type FailureCode = (typeof FAILURE_CODES)[number];

export interface LessonBuildFailed {
  buildId: string;
  code: FailureCode;
  message?: string;
  /** What was rendered before a CANCELLED. */
  renderedSeconds?: number;
}

/** LessonBuildProgressPayload: best effort, never required by learning. */
export interface LessonBuildProgress {
  buildId: string;
  percent: number;
  renderedSeconds?: number;
}

export type BuildResult = { type: "completed"; event: LessonBuildCompleted } | { type: "failed"; event: LessonBuildFailed };

/** What the print page reads from `window.__CINX_LESSON__`. */
export interface PrintPayload {
  lessonTitle: string;
  language: "vi" | "en";
  scenes: LessonScene[];
  /** The style, with its image keys replaced by worker URLs; absent draws the Cinx default. */
  style?: LessonStyle;
  /** Absent for the reading PDF; "slides" asks for one landscape scene per page. */
  mode?: "slides";
}

export const TEMPLATE_FAILURE_CODES = ["MACROS", "ENCRYPTED", "INVALID_FILE", "NO_MASTER", "TOO_LARGE", "READ_FAILED"] as const;
export type TemplateFailureCode = (typeof TEMPLATE_FAILURE_CODES)[number];

/** BrandTemplateImportRequestedPayload. */
export interface BrandTemplateImportRequested {
  templateId: string;
  ownerId: string;
  sourceKey: string;
  outputPrefix: string;
}

export interface ReplacedFont {
  from: string;
  to: FontId;
}

export interface BrandTemplateImportCompleted {
  templateId: string;
  aspect: number;
  layouts: TemplateLayout[];
  mapping: TemplateMapping;
  theme?: { colors: string[]; fonts: string[] };
  replacedFonts: ReplacedFont[];
  warnings: string[];
}

export interface BrandTemplateImportFailed {
  templateId: string;
  code: TemplateFailureCode;
  message?: string;
}

export type TemplateImportResult = { type: "completed"; event: BrandTemplateImportCompleted } | { type: "failed"; event: BrandTemplateImportFailed };
