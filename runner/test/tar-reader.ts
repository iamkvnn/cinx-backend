export interface TarFile {
  path: string;
  dir: boolean;
  mode: number;
  uid: number;
  gid: number;
  content: string;
}

/** Reads the ustar archives `src/tar.ts` writes (enough to check what the runner would extract). */
export function readTar(archive: Buffer): TarFile[] {
  const out: TarFile[] = [];
  const str = (b: Buffer, from: number, len: number) => b.subarray(from, from + len).toString("utf8").replace(/\0.*$/s, "");
  for (let at = 0; at + 512 <= archive.length; ) {
    const head = archive.subarray(at, at + 512);
    if (head.every((x) => x === 0)) break;
    const size = parseInt(str(head, 124, 12), 8);
    const prefix = str(head, 345, 155);
    const name = str(head, 0, 100);
    const dir = head[156] === 0x35;
    out.push({
      path: (prefix ? `${prefix}/${name}` : name).replace(/\/$/, ""),
      dir,
      mode: parseInt(str(head, 100, 8), 8),
      uid: parseInt(str(head, 108, 8), 8),
      gid: parseInt(str(head, 116, 8), 8),
      content: archive.subarray(at + 512, at + 512 + size).toString("utf8"),
    });
    at += 512 + Math.ceil(size / 512) * 512;
  }
  return out;
}
