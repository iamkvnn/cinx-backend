import { DRIVER_VALUE_TYPES, type Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";

/** The files of a FUNCTION-mode attempt, and how many lines the runner put before the learner's first line. */
export interface DriverFiles {
  files: Record<string, string>;
  lineOffset: number;
}

const ALL_TYPES = new Set([...DRIVER_VALUE_TYPES.scalars, ...DRIVER_VALUE_TYPES.arrays, ...DRIVER_VALUE_TYPES.structures]);
const IDENT = /^[A-Za-z_][A-Za-z0-9_]*$/;

/** Rejects a signature the drivers cannot build (the name is pasted into generated code, so it must be an identifier). */
export function checkSignature(sig: LabSignature | null | undefined): LabSignature {
  if (!sig) throw new Error("FUNCTION lab without a signature");
  if (!IDENT.test(sig.functionName)) throw new Error(`bad function name: ${sig.functionName}`);
  for (const p of sig.params) {
    if (!IDENT.test(p.name)) throw new Error(`bad parameter name: ${p.name}`);
    if (!ALL_TYPES.has(p.type)) throw new Error(`unsupported parameter type: ${p.type}`);
  }
  if (!ALL_TYPES.has(sig.returnType)) throw new Error(`unsupported return type: ${sig.returnType}`);
  return sig;
}

/** A runtime's static type for a value type, from the catalog's type map: `int[][]` in C++ is `vector<vector<int>>`. */
export function mapType(runtime: Runtime, type: string): string {
  const types = runtime.types as Record<string, string> | null;
  if (!types) throw new Error(`${runtime.id} has no type map`);
  if (type.endsWith("[]")) return types.list.replace("{t}", mapType(runtime, type.slice(0, -2)));
  const mapped = types[type];
  if (typeof mapped !== "string") throw new Error(`${runtime.id} maps no type ${type}`);
  return mapped;
}

export function countLines(text: string) {
  return text === "" ? 0 : text.split("\n").length - 1;
}
