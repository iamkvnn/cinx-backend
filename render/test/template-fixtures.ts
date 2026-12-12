import JSZip from "jszip";

const NS = `xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"`;
const REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const CT = "application/vnd.openxmlformats-officedocument.presentationml";

/** 12192000 x 6858000 EMU: a 13.333 x 7.5 in slide. */
export const SLIDE = { cx: 12192000, cy: 6858000 };

export const PNG_BYTES = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from("not really a picture")]);
export const JPEG_BYTES = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0]), Buffer.from("jpeg-ish")]);

export const xfrm = (x: number, y: number, cx: number, cy: number) => `<a:xfrm><a:off x="${x}" y="${y}"/><a:ext cx="${cx}" cy="${cy}"/></a:xfrm>`;

export interface PhSpec {
  type?: string;
  idx?: number;
  /** In EMU; absent means the layout inherits the master's box. */
  box?: [number, number, number, number];
  /** An `a:lstStyle` for the placeholder, e.g. `<a:lvl1pPr algn="ctr"><a:defRPr sz="6000" b="1"/></a:lvl1pPr>`. */
  lst?: string;
}

export const ph = (s: PhSpec, id: number) =>
  `<p:sp><p:nvSpPr><p:cNvPr id="${id}" name="ph ${id}"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph${s.type ? ` type="${s.type}"` : ""}${s.idx !== undefined ? ` idx="${s.idx}"` : ""}/></p:nvPr></p:nvSpPr>` +
  `<p:spPr>${s.box ? xfrm(...s.box) : ""}</p:spPr><p:txBody><a:bodyPr/><a:lstStyle>${s.lst ?? ""}</a:lstStyle><a:p><a:r><a:rPr lang="en-US"/><a:t>Click to edit</a:t></a:r></a:p></p:txBody></p:sp>`;

export const rect = (id: number, box: [number, number, number, number], fill: string, prst = "rect", extra = "") =>
  `<p:sp><p:nvSpPr><p:cNvPr id="${id}" name="shape ${id}"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>${xfrm(...box)}<a:prstGeom prst="${prst}"><a:avLst/></a:prstGeom>${fill}${extra}</p:spPr></p:sp>`;

export const picture = (id: number, rId: string, box: [number, number, number, number]) =>
  `<p:pic><p:nvPicPr><p:cNvPr id="${id}" name="pic ${id}"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="${rId}"/></p:blipFill><p:spPr>${xfrm(...box)}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>`;

export const solid = (hex: string) => `<a:solidFill><a:srgbClr val="${hex}"/></a:solidFill>`;
export const scheme = (name: string, transforms = "") => `<a:solidFill><a:schemeClr val="${name}">${transforms}</a:schemeClr></a:solidFill>`;

export interface LayoutSpec {
  name: string;
  type?: string;
  phs: PhSpec[];
  /** Extra shape XML after the placeholders. */
  shapes?: string;
  /** `p:bg` XML. */
  bg?: string;
  /** Extra relationships of the layout (images), by id to the part under `ppt/media/`. */
  media?: Record<string, string>;
  showMasterSp?: boolean;
  /** Extra children of `p:sldLayout` after `p:cSld` (a transition, say). */
  tail?: string;
}

export interface TemplateSpec {
  layouts?: LayoutSpec[];
  slide?: SlideSpec;
  /** Master shapes beside its placeholders. */
  masterShapes?: string;
  /** Extra parts: name to bytes. */
  parts?: Record<string, Uint8Array | string>;
  /** Extra content-type Defaults, e.g. emf. */
  defaults?: Record<string, string>;
  themeFonts?: { major: string; minor: string };
  /** The main part's content type; a .potx has the template one. */
  main?: string;
  size?: { cx: number; cy: number };
  /** Raw XML to put in presentation.xml before the end (a section list, say). */
  presentationTail?: string;
  /** Content type Overrides to add. */
  overrides?: Record<string, string>;
  masterBg?: string;
}

export interface SlideSpec {
  count: number;
}

/** The layouts a typical Office template has, with the types the mapping reads. */
export const standardLayouts = (): LayoutSpec[] => [
  { name: "Title Slide", type: "title", phs: [{ type: "ctrTitle", box: [1524000, 1122363, 9144000, 2387600], lst: `<a:lvl1pPr algn="ctr"><a:defRPr sz="6000"/></a:lvl1pPr>` }, { type: "subTitle", idx: 1, box: [1524000, 3602038, 9144000, 1655762] }] },
  { name: "Title and Content", type: "obj", phs: [{ type: "title" }, { idx: 1 }] },
  { name: "Section Header", type: "secHead", phs: [{ type: "title", box: [831850, 1709738, 10515600, 2852737] }, { type: "body", idx: 1, box: [831850, 4589463, 10515600, 1500187] }] },
  { name: "Two Content", type: "twoObj", phs: [{ type: "title" }, { idx: 1, box: [838200, 1825625, 5181600, 4351338] }, { idx: 2, box: [6172200, 1825625, 5181600, 4351338] }] },
  { name: "Title Only", type: "titleOnly", phs: [{ type: "title" }] },
  { name: "Blank", type: "blank", phs: [] },
];

/** A hand-made package with one slide master, as PowerPoint writes them; every part is the minimum a reader needs. */
export async function buildTemplate(spec: TemplateSpec = {}): Promise<Uint8Array> {
  const layouts = spec.layouts ?? standardLayouts();
  const size = spec.size ?? SLIDE;
  const zip = new JSZip();
  const fonts = spec.themeFonts ?? { major: "Montserrat", minor: "Calibri" };

  const overrides: Record<string, string> = {
    "/ppt/presentation.xml": spec.main ?? `${CT}.presentation.main+xml`,
    "/ppt/slideMasters/slideMaster1.xml": `${CT}.slideMaster+xml`,
    "/ppt/theme/theme1.xml": "application/vnd.openxmlformats-officedocument.theme+xml",
    "/docProps/app.xml": "application/vnd.openxmlformats-officedocument.extended-properties+xml",
    ...Object.fromEntries(layouts.map((_, i) => [`/ppt/slideLayouts/slideLayout${i + 1}.xml`, `${CT}.slideLayout+xml`])),
    ...(spec.slide ? Object.fromEntries(Array.from({ length: spec.slide.count }, (_, i) => [`/ppt/slides/slide${i + 1}.xml`, `${CT}.slide+xml`])) : {}),
    ...(spec.overrides ?? {}),
  };
  const defaults: Record<string, string> = { xml: "application/xml", rels: "application/vnd.openxmlformats-package.relationships+xml", png: "image/png", jpeg: "image/jpeg", ...(spec.defaults ?? {}) };
  zip.file(
    "[Content_Types].xml",
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">${Object.entries(defaults).map(([e, t]) => `<Default Extension="${e}" ContentType="${t}"/>`).join("")}${Object.entries(overrides).map(([p, t]) => `<Override PartName="${p}" ContentType="${t}"/>`).join("")}</Types>`,
  );
  zip.file("_rels/.rels", `<?xml version="1.0" encoding="UTF-8"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="${REL}/officeDocument" Target="ppt/presentation.xml"/><Relationship Id="rId2" Type="${REL}/extended-properties" Target="docProps/app.xml"/></Relationships>`);
  zip.file("docProps/app.xml", `<?xml version="1.0" encoding="UTF-8"?>\n<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Slides>${spec.slide?.count ?? 0}</Slides></Properties>`);

  const slideIds = spec.slide ? Array.from({ length: spec.slide.count }, (_, i) => `<p:sldId id="${256 + i}" r:id="rId${10 + i}"/>`).join("") : "";
  zip.file(
    "ppt/presentation.xml",
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:presentation ${NS}><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>${slideIds ? `<p:sldIdLst>${slideIds}</p:sldIdLst>` : ""}<p:sldSz cx="${size.cx}" cy="${size.cy}"/><p:notesSz cx="6858000" cy="9144000"/>${spec.presentationTail ?? ""}</p:presentation>`,
  );
  zip.file(
    "ppt/_rels/presentation.xml.rels",
    `<?xml version="1.0" encoding="UTF-8"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="${REL}/slideMaster" Target="slideMasters/slideMaster1.xml"/><Relationship Id="rId2" Type="${REL}/theme" Target="theme/theme1.xml"/>${spec.slide ? Array.from({ length: spec.slide.count }, (_, i) => `<Relationship Id="rId${10 + i}" Type="${REL}/slide" Target="slides/slide${i + 1}.xml"/>`).join("") : ""}</Relationships>`,
  );
  zip.file(
    "ppt/theme/theme1.xml",
    `<?xml version="1.0" encoding="UTF-8"?>\n<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Test"><a:themeElements><a:clrScheme name="Test"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F2A44"/></a:dk2><a:lt2><a:srgbClr val="F2F2F2"/></a:lt2><a:accent1><a:srgbClr val="0088CC"/></a:accent1><a:accent2><a:srgbClr val="FF6B4A"/></a:accent2><a:accent3><a:srgbClr val="2E8B57"/></a:accent3><a:accent4><a:srgbClr val="FFC000"/></a:accent4><a:accent5><a:srgbClr val="7030A0"/></a:accent5><a:accent6><a:srgbClr val="00B0F0"/></a:accent6><a:hlink><a:srgbClr val="0563C1"/></a:hlink><a:folHlink><a:srgbClr val="954F72"/></a:folHlink></a:clrScheme><a:fontScheme name="Test"><a:majorFont><a:latin typeface="${fonts.major}"/></a:majorFont><a:minorFont><a:latin typeface="${fonts.minor}"/></a:minorFont></a:fontScheme></a:themeElements></a:theme>`,
  );

  const masterPhs = [
    ph({ type: "title", box: [838200, 365125, 10515600, 1325563] }, 2),
    ph({ type: "body", idx: 1, box: [838200, 1825625, 10515600, 4351338] }, 3),
    ph({ type: "sldNum", idx: 4, box: [8610600, 6356350, 2743200, 365125] }, 4),
  ].join("");
  zip.file(
    "ppt/slideMasters/slideMaster1.xml",
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:sldMaster ${NS}><p:cSld>${spec.masterBg ?? `<p:bg><p:bgPr><a:solidFill><a:schemeClr val="bg1"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>`}<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>${masterPhs}${spec.masterShapes ?? ""}</p:spTree></p:cSld>` +
      `<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>` +
      `<p:sldLayoutIdLst>${layouts.map((_, i) => `<p:sldLayoutId id="${2147483649 + i}" r:id="rId${i + 1}"/>`).join("")}</p:sldLayoutIdLst>` +
      `<p:txStyles><p:titleStyle><a:lvl1pPr algn="l"><a:defRPr sz="4400" b="1"><a:solidFill><a:schemeClr val="tx2"/></a:solidFill><a:latin typeface="+mj-lt"/></a:defRPr></a:lvl1pPr></p:titleStyle>` +
      `<p:bodyStyle><a:lvl1pPr marL="228600" indent="-228600" algn="l"><a:buChar char="&#8226;"/><a:defRPr sz="2800"><a:solidFill><a:schemeClr val="tx1"/></a:solidFill><a:latin typeface="+mn-lt"/></a:defRPr></a:lvl1pPr></p:bodyStyle>` +
      `<p:otherStyle><a:lvl1pPr><a:defRPr sz="1200"><a:latin typeface="+mn-lt"/></a:defRPr></a:lvl1pPr></p:otherStyle></p:txStyles></p:sldMaster>`,
  );
  zip.file(
    "ppt/slideMasters/_rels/slideMaster1.xml.rels",
    `<?xml version="1.0" encoding="UTF-8"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${layouts.map((_, i) => `<Relationship Id="rId${i + 1}" Type="${REL}/slideLayout" Target="../slideLayouts/slideLayout${i + 1}.xml"/>`).join("")}<Relationship Id="rId${layouts.length + 1}" Type="${REL}/theme" Target="../theme/theme1.xml"/></Relationships>`,
  );

  layouts.forEach((l, i) => {
    const n = i + 1;
    zip.file(
      `ppt/slideLayouts/slideLayout${n}.xml`,
      `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:sldLayout ${NS}${l.type ? ` type="${l.type}"` : ""}${l.showMasterSp === false ? ` showMasterSp="0"` : ""}><p:cSld name="${l.name}">${l.bg ?? ""}<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>${l.phs.map((p, k) => ph(p, k + 2)).join("")}${l.shapes ?? ""}</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>${l.tail ?? ""}</p:sldLayout>`,
    );
    zip.file(
      `ppt/slideLayouts/_rels/slideLayout${n}.xml.rels`,
      `<?xml version="1.0" encoding="UTF-8"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="${REL}/slideMaster" Target="../slideMasters/slideMaster1.xml"/>${Object.entries(l.media ?? {}).map(([id, target]) => `<Relationship Id="${id}" Type="${REL}/image" Target="../media/${target}"/>`).join("")}</Relationships>`,
    );
  });

  if (spec.slide) {
    for (let i = 1; i <= spec.slide.count; i++) {
      zip.file(`ppt/slides/slide${i}.xml`, `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<p:sld ${NS}><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/><p:sp><p:nvSpPr><p:cNvPr id="2" name="t"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:spPr/><p:txBody><a:bodyPr/><a:p><a:r><a:t>OLD SLIDE ${i}</a:t></a:r></a:p></p:txBody></p:sp>${picture(3, "rId2", [0, 0, 100, 100])}</p:spTree></p:cSld></p:sld>`);
      zip.file(`ppt/slides/_rels/slide${i}.xml.rels`, `<?xml version="1.0" encoding="UTF-8"?>\n<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="${REL}/slideLayout" Target="../slideLayouts/slideLayout2.xml"/><Relationship Id="rId2" Type="${REL}/image" Target="../media/old-slide-image.png"/></Relationships>`);
    }
    zip.file("ppt/media/old-slide-image.png", PNG_BYTES);
  }
  for (const [name, bytes] of Object.entries(spec.parts ?? {})) zip.file(name, bytes);
  return zip.generateAsync({ type: "uint8array" });
}

/** Parts of an existing package, edited: `edit` gets the zip before it is written out again. */
export async function editPackage(bytes: Uint8Array, edit: (zip: JSZip) => void | Promise<void>): Promise<Uint8Array> {
  const zip = await JSZip.loadAsync(bytes);
  await edit(zip);
  return zip.generateAsync({ type: "uint8array" });
}
