import type { Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";
import { cppDriver } from "./cpp.js";
import { javaDriver } from "./java.js";
import { javascriptDriver, typescriptDriver } from "./javascript.js";
import { pythonDriver } from "./python.js";
import type { DriverFiles } from "./shared.js";

export type { DriverFiles } from "./shared.js";

const DRIVERS: Record<string, (runtime: Runtime, sig: LabSignature, source: string) => DriverFiles> = {
  "python-3.12": pythonDriver,
  "node-22-js": javascriptDriver,
  "node-22-ts": typescriptDriver,
  "java-21": javaDriver,
  "cpp-gcc14": cppDriver,
};

/** The files of a FUNCTION-mode attempt: the learner's source wrapped in the runtime's generated driver. */
export function functionFiles(runtime: Runtime, sig: LabSignature | null | undefined, source: string): DriverFiles {
  const driver = DRIVERS[runtime.id];
  if (!driver) throw new Error(`${runtime.id} has no FUNCTION driver`);
  return driver(runtime, sig as LabSignature, source);
}

/** The file of a PROGRAM-mode attempt: the source as the learner wrote it (Java: Main.java). */
export function programFiles(runtime: Runtime, source: string): DriverFiles {
  return { files: { [runtime.programFileName]: source }, lineOffset: 0 };
}
