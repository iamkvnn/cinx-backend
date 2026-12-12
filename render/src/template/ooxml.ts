import { XMLParser } from "fast-xml-parser";
import JSZip from "jszip";
import type { TemplateFailureCode } from "../types.js";

const MB = 1024 * 1024;
/** What a template may weigh (BR-AIS-11): the upload, the entries, and what they inflate to. */
export const LIMITS = { fileBytes: 100 * MB, entries: 2000, totalBytes: 200 * MB, entryBytes: 50 * MB } as const;

/** A template that cannot be used; `code` is the contract's BrandTemplateImportFailed code. */
export class TemplateError extends Error {
  constructor(readonly code: TemplateFailureCode, message: string) {
    super(message);
  }
}

export interface Package {
  zip: JSZip;
  /** Every file entry (no directories), in archive order. */
  names: string[];
  has(name: string): boolean;
  /** An entry's bytes, or null when it is not there; inflation stops at the caps. */
  bytes(name: string, max?: number): Promise<Uint8Array | null>;
  text(name: string): Promise<string | null>;
  xml(name: string): Promise<El | null>;
}

const OLE_MAGIC = [0xd0, 0xcf, 0x11, 0xe0];

/** The entry count the end-of-central-directory record announces, read before the zip library builds one object per entry. */
function announcedEntries(bytes: Uint8Array): number {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const lowest = Math.max(0, bytes.byteLength - 22 - 0xffff);
  for (let i = bytes.byteLength - 22; i >= lowest; i--) {
    if (view.getUint32(i, true) === 0x06054b50) return view.getUint16(i + 10, true);
  }
  throw new TemplateError("INVALID_FILE", "the file is not a zip package");
}

const declaredSize = (entry: JSZip.JSZipObject): number | null => {
  const size = (entry as unknown as { _data?: { uncompressedSize?: unknown } })._data?.uncompressedSize;
  return typeof size === "number" ? size : null;
};

/** Inflates one entry through the library's stream, giving up as soon as it passes `max` bytes whatever its header claimed. */
function inflateCapped(entry: JSZip.JSZipObject, max: number): Promise<Uint8Array> {
  type Helper = { on(event: string, cb: (...args: never[]) => void): Helper; pause(): Helper; resume(): Helper };
  return new Promise((resolve, reject) => {
    const chunks: Uint8Array[] = [];
    let size = 0;
    let settled = false;
    const finish = (fn: () => void) => {
      if (settled) return;
      settled = true;
      fn();
    };
    const helper = (entry as unknown as { internalStream(type: string): Helper }).internalStream("uint8array");
    helper
      .on("data", ((chunk: Uint8Array) => {
        size += chunk.length;
        if (size > max) {
          helper.pause();
          finish(() => reject(new TemplateError("TOO_LARGE", `an entry inflates past ${Math.floor(max / MB)} MB`)));
        } else chunks.push(chunk);
      }) as never)
      .on("error", ((err: Error) => finish(() => reject(new TemplateError("INVALID_FILE", `a broken entry: ${err.message}`)))) as never)
      .on("end", (() => finish(() => resolve(Buffer.concat(chunks)))) as never)
      .resume();
  });
}

const parser = new XMLParser({
  preserveOrder: true,
  ignoreAttributes: false,
  attributeNamePrefix: "",
  // an entity is never expanded and a DOCTYPE never gets this far (see `parseXml`)
  processEntities: false,
  htmlEntities: false,
  ignoreDeclaration: true,
  ignorePiTags: true,
  parseTagValue: false,
  parseAttributeValue: false,
  trimValues: false,
});

/** An element with its prefix stripped from the name; attributes keep theirs (`r:embed`). */
export interface El {
  name: string;
  attrs: Record<string, string>;
  kids: El[];
  /** The element's own text (`a:t`). */
  text: string;
}

type Raw = Record<string, unknown>;

function convert(items: Raw[]): El[] {
  const out: El[] = [];
  for (const item of items) {
    const key = Object.keys(item).find((k) => k !== ":@");
    if (!key || key === "#text") continue;
    const attrs = (item[":@"] ?? {}) as Record<string, string>;
    const children = (item[key] ?? []) as Raw[];
    const text = children.map((c) => (typeof c["#text"] === "string" ? (c["#text"] as string) : "")).join("");
    out.push({ name: key.includes(":") ? key.slice(key.indexOf(":") + 1) : key, attrs, kids: convert(children), text });
  }
  return out;
}

/** Parses XML as data. A DOCTYPE or entity declaration is refused outright: OOXML has none, and a file with one is not an Office file. */
export function parseXml(text: string): El {
  if (/<!DOCTYPE|<!ENTITY/i.test(text)) throw new TemplateError("INVALID_FILE", "an XML part declares a DOCTYPE or an entity");
  const root = convert(parser.parse(text.replace(/^﻿/, "")) as Raw[])[0];
  if (!root) throw new TemplateError("INVALID_FILE", "an XML part is empty");
  return root;
}

export const kid = (el: El | undefined, name: string): El | undefined => el?.kids.find((k) => k.name === name);
export const kids = (el: El | undefined, name: string): El[] => el?.kids.filter((k) => k.name === name) ?? [];
export const at = (el: El | undefined, ...names: string[]): El | undefined => names.reduce<El | undefined>((e, n) => kid(e, n), el);
/** An attribute in the relationships namespace (`r:embed`, `r:id`), whatever prefix the file chose. */
export const rattr = (el: El | undefined, local: string): string | undefined => {
  if (!el) return undefined;
  for (const [k, v] of Object.entries(el.attrs)) if (k === `r:${local}` || k.endsWith(`:${local}`)) return v;
  return undefined;
};

/** Opens a template for reading only: refuses what BR-AIS-11 refuses, and never inflates more than the caps allow. */
export async function openPackage(bytes: Uint8Array): Promise<Package> {
  if (bytes.byteLength > LIMITS.fileBytes) throw new TemplateError("TOO_LARGE", `the file is over ${LIMITS.fileBytes / MB} MB`);
  if (bytes.byteLength >= 4 && OLE_MAGIC.every((b, i) => bytes[i] === b)) {
    throw new TemplateError("ENCRYPTED", "the file is an Office compound file: password-protected or an old .ppt");
  }
  if (bytes.byteLength < 22 || bytes[0] !== 0x50 || bytes[1] !== 0x4b) throw new TemplateError("INVALID_FILE", "the file is not a zip package");
  const announced = announcedEntries(bytes);
  if (announced > LIMITS.entries || announced === 0xffff) throw new TemplateError("TOO_LARGE", `the package has more than ${LIMITS.entries} entries`);

  let zip: JSZip;
  try {
    zip = await JSZip.loadAsync(bytes);
  } catch (err) {
    throw new TemplateError("INVALID_FILE", `the zip cannot be read: ${(err as Error).message}`);
  }
  const files = Object.values(zip.files).filter((f) => !f.dir);
  if (files.length > LIMITS.entries) throw new TemplateError("TOO_LARGE", `the package has more than ${LIMITS.entries} entries`);
  for (const f of files) {
    if (f.name.startsWith("/") || f.name.includes("\\") || f.name.split("/").includes("..")) throw new TemplateError("INVALID_FILE", "an entry has an unsafe name");
  }
  const names = files.map((f) => f.name);

  const contentTypes = zip.file("[Content_Types].xml");
  if (!contentTypes) throw new TemplateError("INVALID_FILE", "the package has no [Content_Types].xml");
  if (names.some((n) => /(^|\/)vbaProject\.bin$/i.test(n))) throw new TemplateError("MACROS", "the package carries a macro project");
  let total = 0;
  for (const f of files) {
    const size = declaredSize(f);
    if (size === null) continue;
    if (size > LIMITS.entryBytes) throw new TemplateError("TOO_LARGE", `an entry is over ${LIMITS.entryBytes / MB} MB`);
    total += size;
    if (total > LIMITS.totalBytes) throw new TemplateError("TOO_LARGE", `the package inflates past ${LIMITS.totalBytes / MB} MB`);
  }

  let budget = LIMITS.totalBytes;
  const pkg: Package = {
    zip,
    names,
    has: (name) => zip.file(name) !== null,
    async bytes(name, max = LIMITS.entryBytes) {
      const entry = zip.file(name);
      if (!entry) return null;
      const out = await inflateCapped(entry, Math.min(max, LIMITS.entryBytes, budget));
      budget -= out.length;
      return out;
    },
    async text(name) {
      const raw = await pkg.bytes(name);
      return raw ? Buffer.from(raw).toString("utf8") : null;
    },
    async xml(name) {
      const raw = await pkg.text(name);
      return raw === null ? null : parseXml(raw);
    },
  };
  const types = await pkg.text("[Content_Types].xml");
  if (/macroEnabled|vbaProject/i.test(types ?? "")) throw new TemplateError("MACROS", "the package is macro-enabled");
  return pkg;
}

/** The part a relationship target names, from the directory of the part that owns the relationship. */
export function resolvePart(fromPart: string, target: string): string {
  if (target.startsWith("/")) return target.slice(1);
  const dir = fromPart.includes("/") ? fromPart.slice(0, fromPart.lastIndexOf("/")) : "";
  const out: string[] = dir ? dir.split("/") : [];
  for (const seg of target.split("/")) {
    if (seg === "" || seg === ".") continue;
    if (seg === "..") out.pop();
    else out.push(seg);
  }
  return out.join("/");
}

export const relsPath = (part: string) => {
  const slash = part.lastIndexOf("/");
  return `${part.slice(0, slash + 1)}_rels/${part.slice(slash + 1)}.rels`;
};

export interface Rel {
  id: string;
  type: string;
  /** The target part, resolved; null for an external target (never fetched). */
  part: string | null;
  mode?: string;
}

/** The relationships of a part, keyed by id; a part without a .rels file has none. */
export async function relsOf(pkg: Package, part: string): Promise<Map<string, Rel>> {
  const out = new Map<string, Rel>();
  const root = await pkg.xml(relsPath(part));
  for (const r of kids(root ?? undefined, "Relationship")) {
    const { Id, Type, Target, TargetMode } = r.attrs;
    if (!Id || !Target) continue;
    out.set(Id, { id: Id, type: Type ?? "", part: TargetMode === "External" ? null : resolvePart(part, Target), mode: TargetMode });
  }
  return out;
}

export const relKind = (rel: Rel) => rel.type.slice(rel.type.lastIndexOf("/") + 1);

export interface MasterInfo {
  masterPath: string;
  master: El;
  /** The master's layouts in its own order; a layout's position here is its `index`. */
  layoutPaths: string[];
  themePath: string | null;
}

const numberOf = (name: string) => Number(/(\d+)\.xml$/.exec(name)?.[1] ?? 0);

/** The presentation's first slide master and its layouts. */
export async function locateMaster(pkg: Package, presentation: El | null): Promise<MasterInfo> {
  const masters = pkg.names.filter((n) => /^ppt\/slideMasters\/slideMaster\d+\.xml$/.test(n)).sort((a, b) => numberOf(a) - numberOf(b));
  if (masters.length === 0) throw new TemplateError("NO_MASTER", "the package has no slide master");

  let masterPath = masters[0];
  const firstId = rattr(at(presentation ?? undefined, "sldMasterIdLst", "sldMasterId"), "id");
  if (firstId) {
    const target = (await relsOf(pkg, "ppt/presentation.xml")).get(firstId)?.part;
    if (target && pkg.has(target)) masterPath = target;
  }
  const master = await pkg.xml(masterPath);
  if (!master) throw new TemplateError("NO_MASTER", "the slide master is missing");
  const rels = await relsOf(pkg, masterPath);

  let layoutPaths = kids(kid(master, "sldLayoutIdLst"), "sldLayoutId")
    .map((e) => rels.get(rattr(e, "id") ?? "")?.part ?? "")
    .filter((p) => p && pkg.has(p));
  if (layoutPaths.length === 0) {
    layoutPaths = [...rels.values()].filter((r) => relKind(r) === "slideLayout" && r.part && pkg.has(r.part)).map((r) => r.part as string).sort((a, b) => numberOf(a) - numberOf(b));
  }
  const themeRel = [...rels.values()].find((r) => relKind(r) === "theme" && r.part && pkg.has(r.part));
  return { masterPath, master, layoutPaths, themePath: themeRel?.part ?? (pkg.has("ppt/theme/theme1.xml") ? "ppt/theme/theme1.xml" : null) };
}
