import JSZip from "jszip";
import PptxModule from "pptxgenjs";
import { openPackage, parseXml, relsPath, resolvePart, TemplateError, at, kid, kids, locateMaster, type El } from "../template/ooxml.js";
import type { LessonScene, PrintPayload, TemplateMapping } from "../types.js";

const NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main";
const NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const NS_P = "http://schemas.openxmlformats.org/presentationml/2006/main";
const REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const CT = "application/vnd.openxmlformats-officedocument.presentationml";
const MAX_SLIDES = 40;
const MONO = "Courier New";

const esc = (s: string) => s.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, "").replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

interface Ph {
  type: string | null;
  attrs: Record<string, string>;
}

const isTitle = (p: Ph) => p.type === "title" || p.type === "ctrTitle";
const isSubtitle = (p: Ph) => p.type === "subTitle";
const isContent = (p: Ph) => p.type === null || p.type === "body" || p.type === "obj" || p.type === "tx";

/** The placeholders of a layout, in document order. */
function placeholdersOf(layout: El): Ph[] {
  const out: Ph[] = [];
  for (const sp of kids(at(layout, "cSld", "spTree"), "sp")) {
    const ph = at(sp, "nvSpPr", "nvPr", "ph");
    if (ph) out.push({ type: ph.attrs.type ?? null, attrs: ph.attrs });
  }
  return out;
}

/** The text of one paragraph; `mono` and `bold` set the run, `plain` removes the master's bullet. */
function para(text: string, o: { lang: string; plain?: boolean; bold?: boolean; mono?: boolean; size?: number }): string {
  const pPr = o.plain ? `<a:pPr marL="0" indent="0"><a:buNone/></a:pPr>` : "";
  const font = o.mono ? `<a:latin typeface="${MONO}"/><a:cs typeface="${MONO}"/>` : "";
  const rPr = `<a:rPr lang="${o.lang}"${o.size ? ` sz="${o.size}"` : ""}${o.bold ? ` b="1"` : ""} dirty="0">${font}</a:rPr>`;
  return text === "" ? `<a:p>${pPr}<a:endParaRPr lang="${o.lang}" dirty="0"/></a:p>` : `<a:p>${pPr}<a:r>${rPr}<a:t>${esc(text)}</a:t></a:r></a:p>`;
}

class Shapes {
  private id = 1;
  readonly xml: string[] = [];

  placeholder(ph: Ph, name: string, paras: string, fit = true) {
    const attrs = Object.entries(ph.attrs).filter(([k]) => ["type", "idx", "sz", "orient"].includes(k)).map(([k, v]) => ` ${k}="${esc(v)}"`).join("");
    this.xml.push(
      `<p:sp><p:nvSpPr><p:cNvPr id="${++this.id}" name="${esc(name)} ${this.id - 1}"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph${attrs}/></p:nvPr></p:nvSpPr><p:spPr/>` +
        `<p:txBody><a:bodyPr>${fit ? "<a:normAutofit/>" : ""}</a:bodyPr><a:lstStyle/>${paras}</p:txBody></p:sp>`,
    );
  }

  /** A plain text box for content the layout has no placeholder for; the box is in EMU. */
  textBox(name: string, box: { x: number; y: number; w: number; h: number }, paras: string) {
    this.xml.push(
      `<p:sp><p:nvSpPr><p:cNvPr id="${++this.id}" name="${esc(name)} ${this.id - 1}"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>` +
        `<p:spPr><a:xfrm><a:off x="${Math.round(box.x)}" y="${Math.round(box.y)}"/><a:ext cx="${Math.round(box.w)}" cy="${Math.round(box.h)}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>` +
        `<p:txBody><a:bodyPr wrap="square" rtlCol="0"><a:normAutofit/></a:bodyPr><a:lstStyle/>${paras}</p:txBody></p:sp>`,
    );
  }
}

const slideNumber = (lang: string) => `<a:p><a:fld id="{B6F15528-21DE-4FAA-801E-634DDDAF4B2B}" type="slidenum"><a:rPr lang="${lang}"/><a:t>‹#›</a:t></a:fld><a:endParaRPr lang="${lang}"/></a:p>`;

/** Fills a layout's placeholders with one scene's content. Placeholders the scene has nothing for are left off the slide. */
function slideXml(scene: LessonScene, phs: Ph[], size: { cx: number; cy: number }, lang: string): string {
  const shapes = new Shapes();
  const lines = scene.lines ?? [];
  const title = phs.find(isTitle);
  const bodies = phs.filter(isContent);
  const sub = phs.find(isSubtitle);
  const plainLines = (items: string[]) => items.map((t) => para(t, { lang })).join("");
  const content = (ph: Ph | undefined, paras: string, name = "Content", box = { x: size.cx * 0.08, y: size.cy * 0.42, w: size.cx * 0.84, h: size.cy * 0.48 }) => {
    if (!paras) return;
    if (ph) shapes.placeholder(ph, name, paras);
    else shapes.textBox(name, box, paras);
  };

  if (title) shapes.placeholder(title, "Title", para(scene.heading, { lang }));
  else shapes.textBox("Title", { x: size.cx * 0.08, y: size.cy * 0.05, w: size.cx * 0.84, h: size.cy * 0.17 }, para(scene.heading, { lang, bold: true, size: 3200 }));

  switch (scene.kind) {
    case "title":
      content(sub ?? bodies[0], plainLines(lines), "Subtitle");
      break;
    case "code": {
      const code = (scene.code ?? "").replace(/\t/g, "    ").split("\n");
      const sz = code.length > 14 ? 1100 : code.length > 9 ? 1400 : 1800;
      const caption = lines.length ? lines.map((t) => para(t, { lang, plain: true, size: 1600 })).join("") : "";
      const codeParas = scene.code ? code.map((t) => para(t, { lang: "en-US", plain: true, mono: true, size: sz })).join("") : "";
      content(bodies[0] ?? sub, caption + codeParas);
      break;
    }
    case "compare": {
      const columns = (scene.columns ?? []).slice(0, 4);
      const column = (c: NonNullable<LessonScene["columns"]>[number]) => (c.title ? para(c.title, { lang, plain: true, bold: true }) : "") + plainLines(c.items ?? []);
      if (columns.length === 0) content(bodies[0] ?? sub, plainLines(lines));
      else if (columns.length <= bodies.length) columns.forEach((c, i) => content(bodies[i], column(c), `Column ${i + 1}`));
      else content(bodies[0] ?? sub, columns.map(column).join(""));
      break;
    }
    default:
      content(bodies[0] ?? sub, plainLines(lines.length ? lines : scene.kind === "takeaway" ? [scene.heading] : []));
  }
  const number = phs.find((p) => p.type === "sldNum");
  if (number) shapes.placeholder(number, "Slide Number", slideNumber(lang), false);

  return (
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:sld xmlns:a="${NS_A}" xmlns:r="${NS_R}" xmlns:p="${NS_P}"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>` +
    `<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>${shapes.xml.join("")}</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>`
  );
}

const notesXml = (narration: string, lang: string) =>
  `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:notes xmlns:a="${NS_A}" xmlns:r="${NS_R}" xmlns:p="${NS_P}"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>` +
  `<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>` +
  `<p:sp><p:nvSpPr><p:cNvPr id="2" name="Slide Image Placeholder 1"/><p:cNvSpPr><a:spLocks noGrp="1" noRot="1" noChangeAspect="1"/></p:cNvSpPr><p:nvPr><p:ph type="sldImg"/></p:nvPr></p:nvSpPr><p:spPr/></p:sp>` +
  `<p:sp><p:nvSpPr><p:cNvPr id="3" name="Notes Placeholder 2"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr><p:spPr/>` +
  `<p:txBody><a:bodyPr/><a:lstStyle/>${narration.split("\n").map((t) => para(t, { lang })).join("")}</p:txBody></p:sp></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:notes>`;

const relsXml = (rels: { id: string; type: string; target: string }[]) =>
  `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${rels.map((r) => `<Relationship Id="${r.id}" Type="${REL}/${r.type}" Target="${r.target}"/>`).join("")}</Relationships>`;

// the package is CommonJS with a default export: Node hands us the class, the type checker the module object
const PptxGenJS = PptxModule as unknown as typeof PptxModule.default;
let donor: Promise<string> | null = null;

/** A notes master for a template that has none: taken from a one-slide deck PptxGenJS writes, whose notes PowerPoint opens. */
function donorNotesMaster(): Promise<string> {
  donor ??= (async () => {
    const pptx = new PptxGenJS();
    pptx.addSlide().addNotes("x");
    const zip = await JSZip.loadAsync((await pptx.write({ outputType: "uint8array" })) as Uint8Array);
    return (await zip.file("ppt/notesMasters/notesMaster1.xml")!.async("string")) as string;
  })();
  return donor;
}

const attrOf = (tag: string, name: string) => new RegExp(`\\b${name}\\s*=\\s*["']([^"']*)["']`).exec(tag)?.[1];
const elements = (xml: string, tag: string) => xml.match(new RegExp(`<${tag}\\b[^>]*?/>`, "g")) ?? [];

/** Part names a relationships file points to inside the package. */
const internalTargets = (rels: string, part: string) =>
  elements(rels, "Relationship").filter((r) => attrOf(r, "TargetMode") !== "External").map((r) => resolvePart(part, attrOf(r, "Target") ?? "")).filter(Boolean);

const unusedNumber = (names: Iterable<string>, pattern: RegExp) => Math.max(0, ...[...names].map((n) => Number(pattern.exec(n)?.[1] ?? 0))) + 1;

/**
 * The slides PPTX on the template's own master (BR-AIS-14): the template's theme, master and layouts are kept as they are, its
 * slides are removed, and each scene becomes a slide on the layout its kind maps to, its heading and lines in that layout's
 * placeholders and its narration in the notes. Nothing is drawn: the author edits it in PowerPoint. Parts nothing refers to
 * any more (the old slides' media) are left out, and the content types and relationships are rewritten to match.
 */
export async function buildTemplatePptx(source: Uint8Array, lesson: Pick<PrintPayload, "lessonTitle" | "language" | "scenes">, mapping: TemplateMapping): Promise<Uint8Array> {
  const pkg = await openPackage(source);
  const presentationText = await pkg.text("ppt/presentation.xml");
  if (presentationText === null) throw new TemplateError("INVALID_FILE", "the package has no ppt/presentation.xml");
  const presentation = parseXml(presentationText);
  const sldSz = kid(presentation, "sldSz");
  const size = { cx: Number(sldSz?.attrs.cx), cy: Number(sldSz?.attrs.cy) };
  if (!size.cx || !size.cy) throw new TemplateError("INVALID_FILE", "the presentation has no slide size");
  const info = await locateMaster(pkg, presentation);
  if (lesson.scenes.length > MAX_SLIDES) throw new Error(`more than ${MAX_SLIDES} scenes`);
  const lang = lesson.language === "vi" ? "vi-VN" : "en-US";

  // which layout each scene sits on, and what that layout offers
  const layoutPhs = new Map<string, Ph[]>();
  for (const path of info.layoutPaths) {
    const root = await pkg.xml(path);
    layoutPhs.set(path, root ? placeholdersOf(root) : []);
  }
  const fallback = info.layoutPaths.find((p) => layoutPhs.get(p)!.some(isTitle) && layoutPhs.get(p)!.some((x) => isContent(x) || isSubtitle(x))) ?? info.layoutPaths[0];
  const layoutFor = (scene: LessonScene) => info.layoutPaths[mapping[scene.kind]] ?? fallback;

  // everything but what belongs to the old slides, as lazy readers
  const files = new Map<string, () => Promise<Uint8Array>>();
  const textOf = new Map<string, string>();
  const dropped = (n: string) => /^ppt\/(slides|notesSlides|comments)\//.test(n) || n === "docProps/app.xml" || /^docProps\/thumbnail\./.test(n);
  for (const name of pkg.names) if (!dropped(name)) files.set(name, () => pkg.bytes(name).then((b) => b ?? new Uint8Array()));
  const read = async (name: string): Promise<string> => {
    const edited = textOf.get(name);
    if (edited !== undefined) return edited;
    const text = await pkg.text(name);
    if (text === null) throw new TemplateError("INVALID_FILE", `the package has no ${name}`);
    parseXml(text);
    return text;
  };

  // ---- content types, relationships and the presentation, minus the old slides
  let types = await read("[Content_Types].xml");
  types = types.replace(/<Override\b[^>]*?\/>/g, (o) => (/PartName=["']\/(ppt\/(slides|notesSlides|comments)\/|docProps\/app\.xml)/.test(o) ? "" : o));
  // a .potx is a template by content type; the deck is a presentation
  types = types.replace(/(PartName=["']\/ppt\/presentation\.xml["'][^>]*ContentType=["'])[^"']*(["'])/, `$1${CT}.presentation.main+xml$2`);
  const addOverride = (part: string, contentType: string) => {
    types = types.replace("</Types>", `<Override PartName="/${part}" ContentType="${contentType}"/></Types>`);
  };

  let rootRels = await read("_rels/.rels");
  rootRels = rootRels.replace(/<Relationship\b[^>]*?\/>/g, (r) => (/\/(extended-properties|thumbnail)"/.test(r) ? "" : r));
  textOf.set("_rels/.rels", rootRels);

  const presRelsName = relsPath("ppt/presentation.xml");
  let presRels = await read(presRelsName);
  presRels = presRels.replace(/<Relationship\b[^>]*?\/>/g, (r) => (/relationships\/slide"/.test(r) ? "" : r));
  const hasNotesMaster = /relationships\/notesMaster"/.test(presRels);

  const out = new Map<string, string>();
  const slideRelIds: string[] = [];
  const slidePart = (n: number) => `ppt/slides/slide${n}.xml`;
  const notesPart = (n: number) => `ppt/notesSlides/notesSlide${n}.xml`;

  const notesMasterPart = presRels.match(/<Relationship\b[^>]*relationships\/notesMaster"[^>]*\/>/)?.[0];
  let notesMasterPath = notesMasterPart ? resolvePart("ppt/presentation.xml", attrOf(notesMasterPart, "Target") ?? "") : "ppt/notesMasters/notesMaster1.xml";
  let notesMasterRelId = "rIdCinxNm";
  if (hasNotesMaster && !files.has(notesMasterPath)) throw new TemplateError("INVALID_FILE", "the notes master the presentation names is missing");
  if (!hasNotesMaster) {
    notesMasterPath = `ppt/notesMasters/notesMaster${unusedNumber(files.keys(), /notesMaster(\d+)\.xml$/)}.xml`;
    const themePath = `ppt/theme/theme${unusedNumber(files.keys(), /theme(\d+)\.xml$/)}.xml`;
    const theme = info.themePath ? await pkg.bytes(info.themePath) : null;
    if (!theme) throw new TemplateError("INVALID_FILE", "the template has no theme to build a notes master on");
    out.set(notesMasterPath, await donorNotesMaster());
    out.set(relsPath(notesMasterPath), relsXml([{ id: "rId1", type: "theme", target: `../theme/${themePath.slice("ppt/theme/".length)}` }]));
    files.set(themePath, async () => theme);
    addOverride(notesMasterPath, `${CT}.notesMaster+xml`);
    addOverride(themePath, "application/vnd.openxmlformats-officedocument.theme+xml");
    presRels = presRels.replace("</Relationships>", `<Relationship Id="${notesMasterRelId}" Type="${REL}/notesMaster" Target="${notesMasterPath.slice("ppt/".length)}"/></Relationships>`);
  } else notesMasterRelId = attrOf(notesMasterPart as string, "Id") ?? notesMasterRelId;

  lesson.scenes.forEach((scene, i) => {
    const n = i + 1;
    const layout = layoutFor(scene);
    out.set(slidePart(n), slideXml(scene, layoutPhs.get(layout) ?? [], size, lang));
    out.set(relsPath(slidePart(n)), relsXml([
      { id: "rId1", type: "slideLayout", target: `../slideLayouts/${layout.slice(layout.lastIndexOf("/") + 1)}` },
      { id: "rId2", type: "notesSlide", target: `../notesSlides/notesSlide${n}.xml` },
    ]));
    out.set(notesPart(n), notesXml(scene.narration, lang));
    out.set(relsPath(notesPart(n)), relsXml([
      { id: "rId1", type: "notesMaster", target: `../notesMasters/${notesMasterPath.slice(notesMasterPath.lastIndexOf("/") + 1)}` },
      { id: "rId2", type: "slide", target: `../slides/slide${n}.xml` },
    ]));
    addOverride(slidePart(n), `${CT}.slide+xml`);
    addOverride(notesPart(n), `${CT}.notesSlide+xml`);
    const id = `rIdCinxS${n}`;
    slideRelIds.push(id);
    presRels = presRels.replace("</Relationships>", `<Relationship Id="${id}" Type="${REL}/slide" Target="slides/slide${n}.xml"/></Relationships>`);
  });

  let pres = presentationText
    .replace(/<p:sldIdLst\b[^>]*?(?:\/>|>[\s\S]*?<\/p:sldIdLst>)/, "")
    .replace(/<p:custShowLst\b[^>]*?(?:\/>|>[\s\S]*?<\/p:custShowLst>)/, "")
    .replace(/<p:ext\b[^>]*uri=["']\{521415D9-36F7-43E2-AB2F-B90AF26B5E84\}["'][\s\S]*?<\/p:ext>/, "");
  if (!hasNotesMaster) {
    pres = pres.replace(/<\/p:sldMasterIdLst>/, `</p:sldMasterIdLst><p:notesMasterIdLst><p:notesMasterId xmlns:r="${NS_R}" r:id="${notesMasterRelId}"/></p:notesMasterIdLst>`);
  }
  const list = `<p:sldIdLst>${slideRelIds.map((id, i) => `<p:sldId id="${256 + i}" xmlns:r="${NS_R}" r:id="${id}"/>`).join("")}</p:sldIdLst>`;
  if (!/<p:sldSz\b/.test(pres)) throw new TemplateError("INVALID_FILE", "the presentation has no slide size");
  pres = pres.replace(/<p:sldSz\b/, `${list}<p:sldSz`);
  out.set("ppt/presentation.xml", pres);
  out.set(presRelsName, presRels);
  out.set("_rels/.rels", rootRels);

  // ---- keep what the package still reaches
  for (const [name, text] of out) {
    parseXml(text);
    files.set(name, async () => Buffer.from(text, "utf8"));
    textOf.set(name, text);
  }
  const relsText = async (part: string) => {
    const name = relsPath(part);
    if (!files.has(name)) return "";
    return textOf.get(name) ?? (await read(name));
  };
  const reachable = new Set<string>();
  const queue = [""];
  while (queue.length) {
    const part = queue.pop() as string;
    const rels = part === "" ? textOf.get("_rels/.rels") ?? "" : await relsText(part);
    for (const target of internalTargets(rels, part === "" ? "x" : part)) {
      if (!files.has(target) || reachable.has(target)) continue;
      reachable.add(target);
      queue.push(target);
    }
  }
  // the kept overrides must name parts that are there
  types = types.replace(/<Override\b[^>]*?\/>/g, (o) => {
    const part = /PartName=["']\/([^"']*)["']/.exec(o)?.[1];
    return part && !reachable.has(part) ? "" : o;
  });
  parseXml(types);

  const zip = new JSZip();
  zip.file("[Content_Types].xml", types);
  const keep = [...reachable].flatMap((p) => (files.has(relsPath(p)) ? [p, relsPath(p)] : [p]));
  if (files.has("_rels/.rels")) keep.unshift("_rels/.rels");
  for (const name of new Set(keep)) zip.file(name, await (files.get(name) as () => Promise<Uint8Array>)(), { compression: "DEFLATE" });
  return zip.generateAsync({ type: "uint8array", compression: "DEFLATE" });
}

