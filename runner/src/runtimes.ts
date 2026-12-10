import { existsSync, readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parse } from "yaml";
import { config } from "./config.js";

/** One runtime of contracts/labs/cinx-lab-runtimes.yaml. */
export interface Runtime {
  id: string;
  language: string;
  fileName: string;
  programFileName: string;
  timeFactor: number;
  image: string;
  compile: string | null;
  run: string;
  /** The catalog's type map (null for SQL); drivers build their static types from it. */
  types: Record<string, unknown> | null;
}

export interface Catalog {
  runtimes: Map<string, Runtime>;
  valueTypes: { scalars: string[]; arrays: string[]; structures: string[] };
}

/** The runtime ids the runner has a driver (or the SQL flow) for. A catalog that differs is refused at startup. */
export const DRIVER_RUNTIME_IDS = ["python-3.12", "node-22-js", "node-22-ts", "java-21", "cpp-gcc14", "postgres-16"] as const;

/** The value types the drivers can convert; the catalog's `valueTypes` must match exactly. */
export const DRIVER_VALUE_TYPES = {
  scalars: ["int", "long", "double", "bool", "string", "char"],
  arrays: ["int[]", "long[]", "double[]", "bool[]", "string[]", "char[]", "int[][]", "string[][]", "char[][]"],
  structures: ["ListNode", "TreeNode"],
};

const here = dirname(fileURLToPath(import.meta.url));

/** Where the catalog is read from: the configured file, a build copy beside the package, or the repository's contracts. */
export function catalogPath(explicit = config.runtimesFile) {
  const candidates = [explicit, resolve(here, "../contracts/cinx-lab-runtimes.yaml"), resolve(here, "../../contracts/labs/cinx-lab-runtimes.yaml")];
  const found = candidates.find((p) => p && existsSync(p));
  if (!found) throw new Error(`runtime catalog not found; tried ${candidates.filter(Boolean).join(", ")}`);
  return found;
}

function sameSet(a: readonly string[], b: readonly string[]) {
  return a.length === b.length && [...a].sort().join("|") === [...b].sort().join("|");
}

/** Parses the catalog text and checks it against the runner's own driver table; throws on any difference. */
export function parseCatalog(text: string): Catalog {
  const doc = parse(text) as {
    valueTypes?: { scalars?: string[]; arrays?: string[]; structures?: string[] };
    runtimes?: Record<string, unknown>[];
  };
  const problems: string[] = [];
  const vt = doc.valueTypes ?? {};
  for (const key of ["scalars", "arrays", "structures"] as const) {
    if (!sameSet(vt[key] ?? [], DRIVER_VALUE_TYPES[key])) {
      problems.push(`valueTypes.${key} is [${(vt[key] ?? []).join(", ")}] but the drivers handle [${DRIVER_VALUE_TYPES[key].join(", ")}]`);
    }
  }
  const runtimes = new Map<string, Runtime>();
  for (const r of doc.runtimes ?? []) {
    const id = String(r.id);
    runtimes.set(id, {
      id,
      language: String(r.language),
      fileName: String(r.fileName),
      programFileName: String(r.programFileName ?? r.fileName),
      timeFactor: Number(r.timeFactor),
      image: String(r.image),
      compile: r.compile ? String(r.compile) : null,
      run: String(r.run),
      types: (r.types as Record<string, unknown> | null) ?? null,
    });
  }
  const ids = [...runtimes.keys()];
  if (!sameSet(ids, DRIVER_RUNTIME_IDS)) {
    problems.push(`catalog runtimes are [${ids.join(", ")}] but the runner has drivers for [${DRIVER_RUNTIME_IDS.join(", ")}]`);
  }
  for (const r of runtimes.values()) {
    if (!r.image || !Number.isFinite(r.timeFactor) || !r.run) problems.push(`runtime ${r.id} lacks an image, a time factor or a run command`);
  }
  if (problems.length) throw new Error(`runtime catalog does not match the runner:\n- ${problems.join("\n- ")}`);
  return { runtimes, valueTypes: { scalars: vt.scalars!, arrays: vt.arrays!, structures: vt.structures! } };
}

export function loadCatalog(path = catalogPath()): Catalog {
  return parseCatalog(readFileSync(path, "utf8"));
}
