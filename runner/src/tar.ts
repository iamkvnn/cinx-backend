/** A minimal ustar writer: the runner pipes an archive into `tar -x` to put a whole tree into a sandbox in one exec. */
export interface TarEntry {
  path: string;
  /** A directory when absent. */
  content?: string;
  mode: number;
  uid: number;
  gid: number;
}

const BLOCK = 512;

function field(buf: Buffer, offset: number, size: number, value: string | number, octal = false) {
  const text = octal ? Number(value).toString(8).padStart(size - 1, "0") : String(value);
  const bytes = Buffer.from(text, "utf8");
  if (bytes.length > size - (octal ? 1 : 0)) throw new Error(`tar field too long: ${text}`);
  bytes.copy(buf, offset);
}

/** Splits a path into ustar's prefix and name (100 and 155 bytes) at a slash; null when it does not fit. */
export function splitName(path: string): { prefix: string; name: string } | null {
  if (Buffer.byteLength(path) <= 100) return { prefix: "", name: path };
  for (let i = path.lastIndexOf("/"); i > 0; i = path.lastIndexOf("/", i - 1)) {
    const prefix = path.slice(0, i);
    const name = path.slice(i + 1);
    if (Buffer.byteLength(prefix) <= 155 && Buffer.byteLength(name) <= 100 && name) return { prefix, name };
  }
  return null;
}

export function tarArchive(entries: TarEntry[], mtime = 0): Buffer {
  const parts: Buffer[] = [];
  for (const entry of entries) {
    const isDir = entry.content === undefined;
    const body = isDir ? Buffer.alloc(0) : Buffer.from(entry.content!, "utf8");
    const split = splitName(isDir ? `${entry.path}/` : entry.path);
    if (!split) throw new Error(`path too long for tar: ${entry.path}`);
    const head = Buffer.alloc(BLOCK);
    field(head, 0, 100, split.name);
    field(head, 100, 8, entry.mode, true);
    field(head, 108, 8, entry.uid, true);
    field(head, 116, 8, entry.gid, true);
    field(head, 124, 12, body.length, true);
    field(head, 136, 12, mtime, true);
    head.fill(0x20, 148, 156);
    head[156] = isDir ? 0x35 : 0x30;
    head.write("ustar\0", 257, "latin1");
    head.write("00", 263, "latin1");
    field(head, 345, 155, split.prefix);
    const sum = head.reduce((a, b) => a + b, 0);
    head.write(`${sum.toString(8).padStart(6, "0")}\0 `, 148, "latin1");
    parts.push(head, body, Buffer.alloc((BLOCK - (body.length % BLOCK)) % BLOCK));
  }
  parts.push(Buffer.alloc(BLOCK * 2));
  return Buffer.concat(parts);
}

/** Directory entries (parents first) for every parent of the given file paths. */
export function parentDirs(paths: string[]): string[] {
  const dirs = new Set<string>();
  for (const p of paths) {
    const segments = p.split("/").slice(0, -1);
    for (let i = 1; i <= segments.length; i++) dirs.add(segments.slice(0, i).join("/"));
  }
  return [...dirs].sort((a, b) => a.split("/").length - b.split("/").length || a.localeCompare(b));
}
