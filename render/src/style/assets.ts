import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { diagnostic } from "../outcome.js";
import type { ObjectStore } from "../store.js";
import type { LessonStyle, TemplateLayout } from "../types.js";
import type { AssetHost } from "../video/audio-host.js";

const PNG = [0x89, 0x50, 0x4e, 0x47];
const JPEG = [0xff, 0xd8, 0xff];
const startsWith = (b: Uint8Array, magic: number[]) => magic.every((m, i) => b[i] === m);

/** The keys of every image a style names: its logos, and the images of its template's layouts. */
export function styleImageKeys(style: LessonStyle): string[] {
  const keys = new Set<string>();
  for (const k of [style.logo?.light, style.logo?.dark]) if (k) keys.add(k);
  for (const layout of style.template?.layouts ?? []) {
    if (layout.background?.imageKey) keys.add(layout.background.imageKey);
    for (const shape of layout.shapes) if (shape.imageKey) keys.add(shape.imageKey);
  }
  return [...keys];
}

export interface PageStyle {
  /** The style for the page: image keys are worker URLs, an image that could not be read is left out, and the template's source file is not passed on. */
  style: LessonStyle;
  stop(): void;
}

/**
 * Downloads the images a style names into the build's work directory and serves them from the worker's own HTTP server, so the page
 * (which may load only the bundle's origin and the worker's) draws them. A key that cannot be read, or is not a PNG or JPEG, is
 * dropped from the page's copy and logged: the lesson renders without that picture rather than failing.
 */
export async function prepareStyleAssets(style: LessonStyle, deps: { store: ObjectStore; host: AssetHost; buildId: string; workDir: string; log(message: string): void }): Promise<PageStyle> {
  const urls = new Map<string, string>();
  const files = new Map<string, { path: string; contentType: string }>();
  for (const key of styleImageKeys(style)) {
    try {
      const bytes = await deps.store.get(key);
      const png = startsWith(bytes, PNG);
      if (!png && !startsWith(bytes, JPEG)) throw new Error("not a PNG or JPEG");
      const name = `a${files.size}.${png ? "png" : "jpg"}`;
      const path = join(deps.workDir, `asset-${name}`);
      await writeFile(path, bytes);
      files.set(name, { path, contentType: png ? "image/png" : "image/jpeg" });
      urls.set(key, deps.host.assetUrl(deps.buildId, name));
    } catch (err) {
      deps.log(`build ${deps.buildId}: style image ${key} left out: ${diagnostic(err)}`);
    }
  }
  const stop = files.size ? deps.host.registerAssets(deps.buildId, files) : () => {};

  const page: LessonStyle = { ...style };
  if (style.logo) {
    const logo: NonNullable<LessonStyle["logo"]> = {};
    if (style.logo.light && urls.has(style.logo.light)) logo.light = urls.get(style.logo.light);
    if (style.logo.dark && urls.has(style.logo.dark)) logo.dark = urls.get(style.logo.dark);
    page.logo = logo.light || logo.dark ? logo : null;
  }
  if (style.template) {
    const { sourceKey: _source, ...template } = style.template;
    page.template = {
      ...template,
      layouts: style.template.layouts.map((l): TemplateLayout => {
        const background = l.background?.imageKey && !urls.has(l.background.imageKey) ? (l.background.color ? { color: l.background.color } : null) : l.background;
        return {
          ...l,
          ...(background === undefined ? {} : { background: background?.imageKey ? { ...background, imageKey: urls.get(background.imageKey) } : background }),
          shapes: l.shapes.filter((s) => !s.imageKey || urls.has(s.imageKey)).map((s) => (s.imageKey ? { ...s, imageKey: urls.get(s.imageKey) } : s)),
        };
      }),
    };
  }
  return { style: page, stop };
}
