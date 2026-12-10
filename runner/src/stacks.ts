import { existsSync, readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parse } from "yaml";
import { config } from "./config.js";

/** One stack of contracts/labs/cinx-lab-stacks.yaml, as far as the runner needs it. */
export interface Stack {
  id: string;
  language: "node" | "python" | "java" | "sql";
  image: string;
  /** The whole run, install to report, when the job does not say. */
  timeLimitSec: number;
  memoryLimitMb: number;
  /** Paths of the files the stack owns; the runner writes them from `files`, never from the attempt or the bundle. */
  stackFiles: string[];
  /** Test command with `{report}` (a file) or `{reportDir}` (a directory of per-class files). */
  test: string;
  reportDir: boolean;
  files: { path: string; content: string }[];
}

const here = dirname(fileURLToPath(import.meta.url));

/** Where the catalog is read from: the configured file, a build copy beside the package, or the repository's contracts. */
export function stacksPath(explicit = config.stacksFile) {
  const candidates = [explicit, resolve(here, "../contracts/cinx-lab-stacks.yaml"), resolve(here, "../../contracts/labs/cinx-lab-stacks.yaml")];
  const found = candidates.find((p) => p && existsSync(p));
  if (!found) throw new Error(`stack catalog not found; tried ${candidates.filter(Boolean).join(", ")}`);
  return found;
}

const LANGUAGES = ["node", "python", "java", "sql"];

/** Parses the catalog text; throws on a stack the runner could not run. */
export function parseStacks(text: string): Map<string, Stack> {
  const doc = parse(text) as { stacks?: Record<string, unknown>[] };
  const stacks = new Map<string, Stack>();
  const problems: string[] = [];
  for (const raw of doc.stacks ?? []) {
    const id = String(raw.id);
    const template = (raw.template as { path: string; role: string; content: string }[] | undefined) ?? [];
    const stackFiles = ((raw.stackFiles as string[] | undefined) ?? []).map(String);
    const stack: Stack = {
      id,
      language: String(raw.language) as Stack["language"],
      image: String(raw.image ?? ""),
      timeLimitSec: Number(raw.timeLimitSec),
      memoryLimitMb: Number(raw.memoryLimitMb),
      stackFiles,
      test: String(raw.test ?? ""),
      reportDir: raw.reportDir === true,
      files: template.filter((f) => f.role === "STACK").map((f) => ({ path: String(f.path), content: String(f.content) })),
    };
    if (!LANGUAGES.includes(stack.language)) problems.push(`${id}: language ${stack.language} is not one of ${LANGUAGES.join(", ")}`);
    if (!stack.image) problems.push(`${id}: no image`);
    if (!Number.isFinite(stack.timeLimitSec) || !Number.isFinite(stack.memoryLimitMb)) problems.push(`${id}: no time or memory limit`);
    const placeholder = stack.reportDir ? "{reportDir}" : "{report}";
    if (!stack.test.includes(placeholder)) problems.push(`${id}: the test command lacks ${placeholder}`);
    if ([...stack.files.map((f) => f.path)].sort().join("|") !== [...stackFiles].sort().join("|")) problems.push(`${id}: stackFiles differ from the template's STACK files`);
    stacks.set(id, stack);
  }
  if (stacks.size === 0) problems.push("the catalog lists no stack");
  if (problems.length) throw new Error(`stack catalog does not match the runner:\n- ${problems.join("\n- ")}`);
  return stacks;
}

export function loadStacks(path = stacksPath()): Map<string, Stack> {
  return parseStacks(readFileSync(path, "utf8"));
}
