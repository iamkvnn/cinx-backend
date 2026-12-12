import { FAMILY_A_LAYOUTS, type LayoutGrid, type LayoutSet, type LayoutVariant, type LessonScene, type LessonStyle, type SceneKind } from "../types.js";

/** The kinds' family-A names flattened, with the position of each in its kind: split 0, centred 1, list 0, spotlight 1, and so on. */
const FAMILY_A_POSITION = new Map<string, number>(Object.values(FAMILY_A_LAYOUTS).flatMap((names) => names.map((name, i) => [name, i] as const)));

/** `slot-N`: the N-th variant of its kind, N from 1 to `MAX_SLOT`. Variant ids never look like this. */
export const SLOT = /^slot-([1-9]\d*)$/;
const MAX_SLOT = 6;

/** The grid of sets made before `layoutSet.grid`, and of new ones that do not say. */
export const LEGACY_GRID: LayoutGrid = { cols: 12, rows: 6 };
/** The grid a page is drawn on when no layout set carries one (layout-metrics.json › fineGrid). */
export const FINE_GRID: LayoutGrid = { cols: 24, rows: 12 };

/** The style's layout set, when this style is drawn by one: a template wins over it (style-spec.schema.json › layoutSet). */
export const layoutSetOf = (style: LessonStyle | null | undefined): LayoutSet | null => (style && !style.template && style.layoutSet) || null;

/** The grid a set's cells count on; a set without one is read as 12 by 6. */
export const gridOf = (set: LayoutSet): LayoutGrid => set.grid ?? LEGACY_GRID;

/** The grid a scene's `page` counts on: its lesson's set's grid, else the fine grid. */
export const pageGridOf = (style: LessonStyle | null | undefined): LayoutGrid => (style?.layoutSet ? gridOf(style.layoutSet) : FINE_GRID);

/** Whether any scene of a deck is drawn from a layout: the style has a set, or a scene brings a page (a template wins over both). */
export const drawsLayouts = (style: LessonStyle | null | undefined, scenes: readonly LessonScene[]): style is LessonStyle =>
  !!style && !style.template && (!!style.layoutSet || scenes.some((s) => !!s.page));

/**
 * The variant of the set a scene's `layout` names (LessonScene.layout in contracts/asyncapi/cinx-events.yaml; cinx-web applies the
 * same rule): a variant id of the scene's kind; `slot-N`, the N-th variant of its kind, wrapping; a family-A name, read as slot 1 or
 * 2 by its position in its kind; anything else, or no layout, the kind's first variant.
 */
export function resolveVariant(set: LayoutSet, kind: SceneKind, layout: LessonScene["layout"]): LayoutVariant {
  const variants = set.variants[kind];
  if (layout) {
    const byId = variants.find((v) => v.id === layout);
    if (byId) return byId;
    const slot = SLOT.exec(layout);
    if (slot && Number(slot[1]) <= MAX_SLOT) return variants[(Number(slot[1]) - 1) % variants.length];
    const position = FAMILY_A_POSITION.get(layout);
    if (position !== undefined) return variants[position % variants.length];
  }
  return variants[0];
}

/**
 * What a scene is drawn from, or null for family A: its own `page` (wins over every set), else the variant of the style's layout
 * set its `layout` names. A template style draws neither.
 */
export function resolveScene(style: LessonStyle | null | undefined, scene: LessonScene): { variant: LayoutVariant; grid: LayoutGrid } | null {
  if (!style || style.template) return null;
  if (scene.page) return { variant: scene.page, grid: pageGridOf(style) };
  const set = layoutSetOf(style);
  return set ? { variant: resolveVariant(set, scene.kind, scene.layout), grid: gridOf(set) } : null;
}
