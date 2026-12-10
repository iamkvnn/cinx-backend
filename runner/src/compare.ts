import type { Comparator } from "./types.js";

/** Comparators run here, in the runner process: learner code never sees `expected`. */

const normalize = (s: string) => s.replace(/\r\n?/g, "\n");
const tokens = (s: string) => s.split(/\s+/).filter(Boolean);

function numbersClose(a: number, b: number, tolerance: number) {
  if (Number.isInteger(a) && Number.isInteger(b)) return a === b;
  return Math.abs(a - b) <= tolerance * Math.max(1, Math.abs(b));
}

/** Structural JSON equality; numbers that are not both integers match within the tolerance (absolute near 0, relative above 1). */
export function valuesEqual(actual: unknown, expected: unknown, tolerance: number): boolean {
  if (typeof actual === "number" && typeof expected === "number") return numbersClose(actual, expected, tolerance);
  if (Array.isArray(actual) && Array.isArray(expected)) {
    return actual.length === expected.length && actual.every((x, i) => valuesEqual(x, expected[i], tolerance));
  }
  if (actual && expected && typeof actual === "object" && typeof expected === "object" && !Array.isArray(actual) && !Array.isArray(expected)) {
    const a = actual as Record<string, unknown>;
    const e = expected as Record<string, unknown>;
    const keys = Object.keys(e);
    return Object.keys(a).length === keys.length && keys.every((k) => k in a && valuesEqual(a[k], e[k], tolerance));
  }
  return actual === expected;
}

function compareValue(actual: string, expected: string, tolerance: number) {
  try {
    return valuesEqual(JSON.parse(actual), JSON.parse(expected), tolerance);
  } catch {
    return false;
  }
}

function compareFloat(actual: string, expected: string, tolerance: number) {
  const a = tokens(actual);
  const e = tokens(expected);
  if (a.length !== e.length) return false;
  return a.every((tok, i) => {
    if (tok === e[i]) return true;
    const x = Number(tok);
    const y = Number(e[i]);
    return Number.isFinite(x) && Number.isFinite(y) && numbersClose(x, y, tolerance);
  });
}

/** Whether the program's stdout matches the case's expected output under the lab's comparator. */
export function matches(comparator: Comparator, actual: string, expected: string, floatTolerance: number): boolean {
  switch (comparator) {
    case "VALUE":
      return compareValue(actual, expected, floatTolerance);
    case "EXACT":
      return normalize(actual) === normalize(expected);
    case "TOKENS": {
      const a = tokens(actual);
      const e = tokens(expected);
      return a.length === e.length && a.every((t, i) => t === e[i]);
    }
    case "FLOAT":
      return compareFloat(actual, expected, floatTolerance);
    default:
      throw new Error(`unknown comparator ${String(comparator)}`);
  }
}
