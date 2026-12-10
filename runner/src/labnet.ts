/** Addresses for the per-machine networks: every machine gets a small subnet cut from one dedicated pool, so none clashes with the host's or compose's ranges. */

/** A /28 holds the gateway, the proxy, the machine and a few spares. */
export const MACHINE_PREFIX_LEN = 28;

const toInt = (ip: string) => ip.split(".").reduce((acc, octet) => acc * 256 + Number(octet), 0);
const toIp = (n: number) => [24, 16, 8, 0].map((shift) => Math.floor(n / 2 ** shift) % 256).join(".");

/** An IPv4 CIDR as its first and one-past-last address; null when it is not one. */
export function parseCidr(cidr: string): { start: number; end: number; len: number } | null {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\/(\d{1,2})$/.exec(cidr.trim());
  if (!m) return null;
  const octets = m.slice(1, 5).map(Number);
  const len = Number(m[5]);
  if (octets.some((o) => o > 255) || len > 32) return null;
  const size = 2 ** (32 - len);
  const start = Math.floor(toInt(octets.join(".")) / size) * size;
  return { start, end: start + size, len };
}

/** The pool, refused when it is not IPv4, is a single address or cannot hold even one machine subnet. */
export function checkPool(pool: string): string {
  const p = parseCidr(pool);
  if (!p || p.len < 8 || p.len > MACHINE_PREFIX_LEN) throw new Error(`RUNNER_LAB_POOL "${pool}" is not an IPv4 CIDR between /8 and /${MACHINE_PREFIX_LEN}`);
  return pool.trim();
}

/** The first machine subnet of the pool (from `from`, wrapping) that overlaps none of `used`; null when the pool is full. */
export function pickSubnet(pool: string, used: string[], from: number): string | null {
  const p = parseCidr(checkPool(pool))!;
  const step = 2 ** (32 - MACHINE_PREFIX_LEN);
  const count = (p.end - p.start) / step;
  const taken = used.map(parseCidr).filter((u): u is NonNullable<typeof u> => u !== null);
  for (let i = 0; i < count; i++) {
    const start = p.start + ((from + i) % count) * step;
    if (!taken.some((u) => u.start < start + step && start < u.end)) return `${toIp(start)}/${MACHINE_PREFIX_LEN}`;
  }
  return null;
}
