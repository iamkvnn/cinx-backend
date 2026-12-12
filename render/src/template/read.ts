import type { Box, FontId, ReplacedFont, TemplateLayout, TemplateShape, TemplateText } from "../types.js";
import { firstColor, isListedFace, mapFont, type ColorContext } from "./colors.js";
import { at, kid, locateMaster, openPackage, rattr, relsOf, TemplateError, type El, type Package, type Rel } from "./ooxml.js";

const EMU_PER_POINT = 12700;
const MAX_LAYOUTS = 30;
const MAX_TEXTS = 12;
const MAX_SHAPES = 40;
const MAX_IMAGES = 30;
const MAX_IMAGE_BYTES = 10 * 1024 * 1024;

export interface ExtractedImage {
  key: string;
  bytes: Uint8Array;
  contentType: "image/png" | "image/jpeg";
}

export interface ReadResult {
  aspect: number;
  layouts: TemplateLayout[];
  /** Each layout's `type` attribute (`title`, `obj`, `secHead`...), aligned with `layouts`; the contract does not carry it. */
  layoutTypes: (string | null)[];
  theme: { colors: string[]; fonts: string[] };
  replacedFonts: ReplacedFont[];
  /** Codes of what was not kept, once each: SMARTART, CHART, EFFECTS, UNSUPPORTED_IMAGE... */
  warnings: string[];
  images: ExtractedImage[];
}

interface Xfrm {
  x: number;
  y: number;
  cx: number;
  cy: number;
}

interface TextProps {
  size?: number;
  bold?: boolean;
  align?: "left" | "center" | "right";
  color?: string;
  font?: string;
}

interface Placeholder {
  type: string | null;
  idx: string | null;
  xfrm: Xfrm | null;
  props: TextProps;
}

interface Affine {
  ax: number;
  bx: number;
  ay: number;
  by: number;
}

interface Scene {
  placeholders: Placeholder[];
  shapes: TemplateShape[];
}

const num = (v: string | undefined) => (v === undefined || v === "" || !Number.isFinite(Number(v)) ? undefined : Number(v));
const round4 = (n: number) => Math.round(n * 10000) / 10000;
const unit = (n: number) => Math.min(1, Math.max(0, n));

const PNG = [0x89, 0x50, 0x4e, 0x47];
const JPEG = [0xff, 0xd8, 0xff];
const startsWith = (b: Uint8Array, magic: number[]) => magic.every((m, i) => b[i] === m);

const ROLE: Record<string, TemplateText["role"] | null> = {
  title: "title", ctrTitle: "title", subTitle: "subtitle", ftr: "footer", sldNum: "slideNumber",
  body: "body", obj: "body", tx: "body",
  dt: null, pic: null, chart: null, tbl: null, media: null, clipArt: null, dgm: null, hdr: null, sldImg: null,
};

/** The master placeholder family a layout placeholder inherits from. */
const masterFamily = (type: string | null) => (type === "title" || type === "ctrTitle" ? "title" : type === "ftr" || type === "dt" || type === "sldNum" ? type : "body");

const GRAPHIC: Record<string, string> = { diagram: "SMARTART", chart: "CHART", table: "TABLE" };
const PRESETS = new Set(["rect", "roundRect", "ellipse", "line", "straightConnector1"]);

/** Reads the first slide master of a .pptx/.potx as data: layouts as boxes, shapes and images. Nothing in the file is run or rendered. */
export async function readTemplate(bytes: Uint8Array, opts: { outputPrefix: string }): Promise<ReadResult> {
  const pkg = await openPackage(bytes);
  try {
    return await new Reader(pkg, opts.outputPrefix.replace(/\/+$/, "")).read();
  } catch (err) {
    if (err instanceof TemplateError) throw err;
    throw new TemplateError("READ_FAILED", `the template could not be read: ${(err as Error)?.message ?? err}`);
  }
}

class Reader {
  private readonly warnings = new Set<string>();
  private readonly fonts = new Map<string, FontId>();
  private readonly images: ExtractedImage[] = [];
  private readonly imageKeys = new Map<string, string | null>();
  private theme: Record<string, string> = {};
  private themeFonts = { major: "", minor: "" };
  private slideH = 1;
  private slideW = 1;

  constructor(private readonly pkg: Package, private readonly prefix: string) {}

  private warn(code: string) {
    this.warnings.add(code);
  }

  async read(): Promise<ReadResult> {
    const presentation = await this.pkg.xml("ppt/presentation.xml");
    if (!presentation) throw new TemplateError("INVALID_FILE", "the package has no ppt/presentation.xml");
    const size = kid(presentation, "sldSz");
    const cx = num(size?.attrs.cx);
    const cy = num(size?.attrs.cy);
    if (!cx || !cy) throw new TemplateError("INVALID_FILE", "the presentation has no slide size");
    const aspect = cx / cy;
    if (aspect < 1 || aspect > 2.5) throw new TemplateError("READ_FAILED", `a slide of ${cx} by ${cy} is not landscape between 1:1 and 2.5:1`);
    this.slideW = cx;
    this.slideH = cy;

    const info = await locateMaster(this.pkg, presentation);
    await this.readTheme(info.themePath);
    const masterCtx = this.colorContext(info.master, undefined);
    const masterRels = await relsOf(this.pkg, info.masterPath);
    const master = await this.walk(at(info.master, "cSld", "spTree"), masterRels, masterCtx, { ax: 1, bx: 0, ay: 1, by: 0 });
    const masterBg = await this.background(kid(info.master, "cSld"), masterRels, masterCtx);
    this.effectsIn(info.master);
    const styles = kid(info.master, "txStyles");

    if (info.layoutPaths.length > MAX_LAYOUTS) this.warn("TOO_MANY_LAYOUTS");
    const layouts: TemplateLayout[] = [];
    const layoutTypes: (string | null)[] = [];
    for (const [index, path] of info.layoutPaths.slice(0, MAX_LAYOUTS).entries()) {
      const root = await this.pkg.xml(path);
      if (!root) continue;
      const rels = await relsOf(this.pkg, path);
      const ctx = this.colorContext(info.master, root);
      const own = await this.walk(at(root, "cSld", "spTree"), rels, ctx, { ax: 1, bx: 0, ay: 1, by: 0 });
      this.effectsIn(root);
      const bg = (await this.background(kid(root, "cSld"), rels, ctx)) ?? masterBg;

      const texts: TemplateText[] = [];
      for (const ph of own.placeholders) {
        const role = ROLE[ph.type ?? "body"] ?? (ph.type === null ? "body" : null);
        if (!role) continue;
        const inherited = master.placeholders.find((m) => masterFamily(m.type) === masterFamily(ph.type));
        const xfrm = ph.xfrm ?? inherited?.xfrm;
        if (!xfrm) continue;
        const text = this.textBox(role, xfrm, ph, inherited, styles, ctx);
        if (text) texts.push(text);
      }
      const showMaster = root.attrs.showMasterSp !== "0";
      let shapes = [...(showMaster ? master.shapes : []), ...own.shapes];
      if (texts.length > MAX_TEXTS || shapes.length > MAX_SHAPES) this.warn("TRUNCATED");
      shapes = shapes.slice(0, MAX_SHAPES);
      const name = (kid(root, "cSld")?.attrs.name || `Layout ${index + 1}`).slice(0, 120);
      layouts.push({ index, name, background: bg ?? null, texts: texts.slice(0, MAX_TEXTS), shapes });
      layoutTypes.push(root.attrs.type ?? null);
    }
    if (layouts.length === 0) throw new TemplateError("NO_MASTER", "the slide master has no readable layout");

    for (const f of [this.themeFonts.major, this.themeFonts.minor]) if (f) this.fontId(f);
    const replacedFonts: ReplacedFont[] = [...this.fonts].filter(([from, to]) => !isListedFace(from, to)).map(([from, to]) => ({ from, to }));
    return {
      aspect: round4(aspect),
      layouts,
      layoutTypes,
      theme: {
        colors: [...new Set(["dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6"].map((k) => this.theme[k]).filter(Boolean).map((h) => `#${h}`))],
        fonts: [...new Set([this.themeFonts.major, this.themeFonts.minor].filter(Boolean))],
      },
      replacedFonts,
      warnings: [...this.warnings],
      images: this.images,
    };
  }

  private async readTheme(path: string | null) {
    const root = path ? await this.pkg.xml(path) : null;
    const elements = at(root ?? undefined, "themeElements");
    for (const slot of at(elements, "clrScheme")?.kids ?? []) {
      const c = slot.kids[0];
      const hex = c?.name === "srgbClr" ? c.attrs.val : c?.name === "sysClr" ? c.attrs.lastClr : undefined;
      if (hex && /^[0-9A-Fa-f]{6}$/.test(hex)) this.theme[slot.name] = hex.toUpperCase();
    }
    const face = (which: string) => at(elements, "fontScheme", which, "latin")?.attrs.typeface ?? "";
    this.themeFonts = { major: face("majorFont"), minor: face("minorFont") };
  }

  private colorContext(master: El, layout: El | undefined): ColorContext {
    const override = at(layout, "clrMapOvr", "overrideClrMapping");
    return { theme: this.theme, clrMap: { ...(kid(master, "clrMap")?.attrs ?? {}), ...(override?.attrs ?? {}) } };
  }

  private effectsIn(root: El) {
    if (kid(root, "timing") || kid(root, "transition")) this.warn("EFFECTS");
  }

  /** A face name through the theme's placeholders (`+mj-lt`, `+mn-lt`) to its listed id; every face seen is remembered for the replaced list. */
  private fontId(family: string): FontId {
    const name = family === "+mj-lt" ? this.themeFonts.major : family === "+mn-lt" ? this.themeFonts.minor : family;
    const id = mapFont(name || "Noto Sans");
    if (name) this.fonts.set(name, id);
    return id;
  }

  private async background(cSld: El | undefined, rels: Map<string, Rel>, ctx: ColorContext): Promise<TemplateLayout["background"] | undefined> {
    const bg = kid(cSld, "bg");
    if (!bg) return undefined;
    const ref = kid(bg, "bgRef");
    if (ref) {
      const color = firstColor(ref, ctx);
      return color ? { color } : undefined;
    }
    const props = kid(bg, "bgPr");
    const solid = kid(props, "solidFill");
    if (solid) {
      const color = firstColor(solid, ctx);
      return color ? { color } : undefined;
    }
    const grad = kid(props, "gradFill");
    if (grad) {
      this.warn("EFFECTS");
      const color = firstColor(at(grad, "gsLst", "gs"), ctx);
      return color ? { color } : undefined;
    }
    const blip = at(props, "blipFill", "blip");
    if (blip) {
      const imageKey = await this.image(rels.get(rattr(blip, "embed") ?? ""));
      return imageKey ? { imageKey } : undefined;
    }
    return undefined;
  }

  /** The key an extracted image is written under, or null when it is skipped (listed in the warnings). */
  private async image(rel: Rel | undefined): Promise<string | null> {
    if (!rel?.part) {
      this.warn("UNSUPPORTED_IMAGE");
      return null;
    }
    const cached = this.imageKeys.get(rel.part);
    if (cached !== undefined) return cached;
    const ext = rel.part.slice(rel.part.lastIndexOf(".") + 1).toLowerCase();
    let key: string | null = null;
    if ((ext === "png" || ext === "jpg" || ext === "jpeg") && this.images.length < MAX_IMAGES) {
      let bytes: Uint8Array | null = null;
      try {
        bytes = await this.pkg.bytes(rel.part, MAX_IMAGE_BYTES);
      } catch (err) {
        if (!(err instanceof TemplateError) || err.code !== "TOO_LARGE") throw err;
      }
      const png = bytes ? startsWith(bytes, PNG) : false;
      if (bytes && (png || startsWith(bytes, JPEG))) {
        key = `${this.prefix}/image-${this.images.length + 1}.${png ? "png" : "jpg"}`;
        this.images.push({ key, bytes, contentType: png ? "image/png" : "image/jpeg" });
      }
    } else if (this.images.length >= MAX_IMAGES && (ext === "png" || ext === "jpg" || ext === "jpeg")) this.warn("TOO_MANY_IMAGES");
    if (!key) this.warn("UNSUPPORTED_IMAGE");
    this.imageKeys.set(rel.part, key);
    return key;
  }

  private xfrmOf(spPr: El | undefined, group?: El): Xfrm | null {
    const x = at(spPr ?? group, "xfrm");
    const off = kid(x, "off");
    const ext = kid(x, "ext");
    const [ox, oy, cx, cy] = [num(off?.attrs.x), num(off?.attrs.y), num(ext?.attrs.cx), num(ext?.attrs.cy)];
    if (ox === undefined || oy === undefined || cx === undefined || cy === undefined) return null;
    if (x?.attrs.rot && Number(x.attrs.rot) !== 0) this.warn("ROTATION_IGNORED");
    return { x: ox, y: oy, cx, cy };
  }

  private box(x: Xfrm, t: Affine): Box {
    const left = unit((t.ax * x.x + t.bx) / this.slideW);
    const top = unit((t.ay * x.y + t.by) / this.slideH);
    const w = Math.min(unit((t.ax * x.cx) / this.slideW), 1 - left);
    const h = Math.min(unit((t.ay * x.cy) / this.slideH), 1 - top);
    return { x: round4(left), y: round4(top), w: round4(w), h: round4(h) };
  }

  /** The shapes and placeholders of a shape tree, in z-order; groups are flattened through their transform. */
  private async walk(tree: El | undefined, rels: Map<string, Rel>, ctx: ColorContext, t: Affine): Promise<Scene> {
    const out: Scene = { placeholders: [], shapes: [] };
    await this.collect(tree, rels, ctx, t, out);
    return out;
  }

  private async collect(tree: El | undefined, rels: Map<string, Rel>, ctx: ColorContext, t: Affine, out: Scene): Promise<void> {
    for (const el of tree?.kids ?? []) {
      if (el.name === "AlternateContent") {
        const pick = kid(el, "Fallback") ?? kid(el, "Choice");
        if (pick) await this.collect(pick, rels, ctx, t, out);
      } else if (el.name === "grpSp") {
        this.warn("GROUP_FLATTENED");
        const spPr = kid(el, "grpSpPr");
        const x = kid(kid(spPr, "xfrm"), "off");
        const e = kid(kid(spPr, "xfrm"), "ext");
        const co = kid(kid(spPr, "xfrm"), "chOff");
        const ce = kid(kid(spPr, "xfrm"), "chExt");
        const [ox, oy, cx, cy, cox, coy, ccx, ccy] = [num(x?.attrs.x), num(x?.attrs.y), num(e?.attrs.cx), num(e?.attrs.cy), num(co?.attrs.x) ?? 0, num(co?.attrs.y) ?? 0, num(ce?.attrs.cx), num(ce?.attrs.cy)];
        if (ox === undefined || oy === undefined || !cx || !cy || !ccx || !ccy) continue;
        const kx = cx / ccx;
        const ky = cy / ccy;
        await this.collect(el, rels, ctx, { ax: t.ax * kx, bx: t.ax * (ox - cox * kx) + t.bx, ay: t.ay * ky, by: t.ay * (oy - coy * ky) + t.by }, out);
      } else if (el.name === "graphicFrame") {
        const uri = at(el, "graphic", "graphicData")?.attrs.uri ?? "";
        this.warn(GRAPHIC[uri.slice(uri.lastIndexOf("/") + 1)] ?? "UNSUPPORTED_OBJECT");
      } else if (el.name === "sp" || el.name === "cxnSp") this.shape(el, ctx, t, out);
      else if (el.name === "pic") await this.picture(el, rels, t, out);
    }
  }

  private shape(el: El, ctx: ColorContext, t: Affine, out: Scene) {
    const spPr = kid(el, "spPr");
    const ph = at(el, "nvSpPr", "nvPr", "ph");
    if (ph) {
      out.placeholders.push({ type: ph.attrs.type ?? null, idx: ph.attrs.idx ?? null, xfrm: this.xfrmOf(spPr), props: this.propsOf(kid(el, "txBody"), ctx) });
      return;
    }
    if (spPr && (kid(spPr, "effectLst")?.kids.length || kid(spPr, "scene3d") || kid(spPr, "sp3d"))) this.warn("EFFECTS");
    if (kid(spPr, "custGeom")) return void this.warn("UNSUPPORTED_SHAPE");
    const prst = at(spPr, "prstGeom")?.attrs.prst ?? (el.name === "cxnSp" ? "line" : "rect");
    if (!PRESETS.has(prst)) return void this.warn("UNSUPPORTED_SHAPE");
    const xfrm = this.xfrmOf(spPr);
    if (!xfrm) return;
    if ((kid(el, "txBody")?.kids ?? []).some((p) => p.kids.some((r) => r.name === "r" && r.kids.some((x) => x.name === "t" && x.text.trim())))) this.warn("STATIC_TEXT");
    const style = kid(el, "style");
    const isLine = prst === "line" || prst === "straightConnector1";
    const fill = isLine ? undefined : this.fillOf(spPr, kid(style, "fillRef"), ctx);
    const stroke = this.strokeOf(spPr, kid(style, "lnRef"), ctx);
    const type = isLine ? "line" : prst === "roundRect" ? "roundRect" : prst === "ellipse" ? "ellipse" : "rect";
    if (type === "line" ? !stroke : !fill && !stroke) return;
    out.shapes.push({ type, box: this.box(xfrm, t), ...(fill ? { fill } : {}), ...(stroke ? { stroke } : {}) });
  }

  private fillOf(spPr: El | undefined, ref: El | undefined, ctx: ColorContext): string | undefined {
    if (kid(spPr, "noFill")) return undefined;
    const solid = kid(spPr, "solidFill");
    if (solid) return firstColor(solid, ctx);
    const grad = kid(spPr, "gradFill") ?? kid(spPr, "pattFill");
    if (grad) {
      this.warn("EFFECTS");
      return firstColor(at(grad, "gsLst", "gs") ?? kid(grad, "fgClr"), ctx);
    }
    return ref && ref.attrs.idx !== "0" ? firstColor(ref, ctx) : undefined;
  }

  private strokeOf(spPr: El | undefined, ref: El | undefined, ctx: ColorContext): string | undefined {
    const ln = kid(spPr, "ln");
    if (ln) {
      if (kid(ln, "noFill")) return undefined;
      const solid = kid(ln, "solidFill");
      if (solid) return firstColor(solid, ctx);
    }
    return ref && ref.attrs.idx !== "0" ? firstColor(ref, ctx) : undefined;
  }

  private async picture(el: El, rels: Map<string, Rel>, t: Affine, out: Scene) {
    const blip = at(el, "blipFill", "blip");
    const xfrm = this.xfrmOf(kid(el, "spPr"));
    if (!blip || !xfrm) return;
    const imageKey = await this.image(rels.get(rattr(blip, "embed") ?? ""));
    if (imageKey) out.shapes.push({ type: "image", box: this.box(xfrm, t), imageKey });
  }

  /** Text properties of the first level of a text body: its list style, then its first run. */
  private propsOf(txBody: El | undefined, ctx: ColorContext): TextProps {
    const lvl = at(txBody, "lstStyle", "lvl1pPr");
    const run = at(txBody, "p", "r", "rPr");
    const para = at(txBody, "p", "pPr");
    return merge(this.propsFrom(lvl, kid(lvl, "defRPr"), ctx), this.propsFrom(para, run ?? at(txBody, "p", "endParaRPr"), ctx));
  }

  private propsFrom(pPr: El | undefined, rPr: El | undefined, ctx: ColorContext): TextProps {
    const algn = pPr?.attrs.algn;
    const sz = num(rPr?.attrs.sz);
    return {
      ...(sz ? { size: sz } : {}),
      ...(rPr?.attrs.b !== undefined ? { bold: rPr.attrs.b === "1" || rPr.attrs.b === "true" } : {}),
      ...(algn === "ctr" ? { align: "center" as const } : algn === "r" ? { align: "right" as const } : algn === "l" ? { align: "left" as const } : {}),
      ...(kid(rPr, "solidFill") ? { color: firstColor(kid(rPr, "solidFill"), ctx) } : {}),
      ...(at(rPr, "latin")?.attrs.typeface ? { font: at(rPr, "latin")?.attrs.typeface } : {}),
    };
  }

  private textBox(role: TemplateText["role"], xfrm: Xfrm, ph: Placeholder, inherited: Placeholder | undefined, styles: El | undefined, ctx: ColorContext): TemplateText | null {
    const style = kid(styles, role === "title" ? "titleStyle" : role === "body" || role === "subtitle" ? "bodyStyle" : "otherStyle");
    const lvl = kid(style, "lvl1pPr");
    const fromStyle = this.propsFrom(lvl, kid(lvl, "defRPr"), ctx);
    const props = merge(ph.props, inherited?.props ?? {}, fromStyle);
    const family = props.font ?? (role === "title" ? "+mj-lt" : "+mn-lt");
    const font = this.fontId(family);
    const pt = props.size ? props.size / 100 : role === "title" ? 44 : role === "footer" || role === "slideNumber" ? 12 : 28;
    const size = Math.min(0.2, Math.max(0.01, round4((pt * EMU_PER_POINT) / this.slideH)));
    return {
      role,
      box: this.box(xfrm, { ax: 1, bx: 0, ay: 1, by: 0 }),
      font,
      size,
      ...(props.color ? { color: props.color } : {}),
      ...(props.bold !== undefined ? { bold: props.bold } : {}),
      ...(props.align ? { align: props.align } : {}),
    };
  }
}

/** The first defined value of each property wins. */
function merge(...list: TextProps[]): TextProps {
  const out: TextProps = {};
  for (const p of list) for (const [k, v] of Object.entries(p)) if (v !== undefined && !(k in out)) (out as Record<string, unknown>)[k] = v;
  return out;
}

