import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parse } from "yaml";
import { parseStacks } from "../src/stacks.ts";
import type { FileRole, LabRunRequested, ProjectBundle } from "../src/types.ts";
import { repoRoot, testConfig } from "./fixtures.ts";

export const stacksText = readFileSync(resolve(repoRoot, "contracts/labs/cinx-lab-stacks.yaml"), "utf8");
export const stacks = parseStacks(stacksText);

interface TemplateFile {
  path: string;
  role: "EDITABLE" | FileRole;
  content: string;
}

export const templates = new Map<string, TemplateFile[]>(
  (parse(stacksText) as { stacks: { id: string; template: TemplateFile[] }[] }).stacks.map((s) => [s.id, s.template]),
);

const TODO = "TODO: viết phần này";

/** The solution tree: marker lines dropped, the code between them kept. */
export function solutionOf(content: string) {
  return content
    .split("\n")
    .filter((l) => !/^\s*(\/\/|#|--|<!--)\s*(BEGIN|END) SOLUTION/.test(l))
    .join("\n");
}

/** The starter by learning's `LabStarters.file` rule: each BEGIN/END region becomes one TODO line (`pass  # TODO` in Python). */
export function starterOf(path: string, content: string) {
  const lines = content.split("\n");
  const out: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const m = /^(\s*)(\/\/|#|--|<!--)\s*BEGIN SOLUTION/.exec(lines[i]);
    const end = m ? lines.findIndex((l, j) => j > i && /^\s*(\/\/|#|--|<!--)\s*END SOLUTION/.test(l)) : -1;
    if (!m || end < 0) {
      out.push(lines[i]);
      continue;
    }
    const python = path.endsWith(".py");
    out.push(m[1] + (m[2] === "<!--" ? `<!-- ${TODO} -->` : m[2] === "#" ? (python ? `pass  # ${TODO}` : `# ${TODO}`) : `${m[2]} ${TODO}`));
    i = end;
  }
  return out.join("\n");
}

export interface Project {
  bundle: ProjectBundle;
  /** The editable files, solution or starter. */
  files: Record<string, string>;
}

/** A project from a stack's template; the bundle carries every non-editable file (the stack's own included, as learning sends them). */
export function projectOf(stackId: string, kind: "solution" | "starter", extraFiles: { path: string; role: FileRole; content: string }[] = []): Project {
  const template = templates.get(stackId)!;
  const files: Record<string, string> = {};
  for (const f of template.filter((t) => t.role === "EDITABLE")) files[f.path] = kind === "solution" ? solutionOf(f.content) : starterOf(f.path, f.content);
  return {
    files,
    bundle: {
      releaseId: "rel",
      lessonId: "les",
      contentHash: "h",
      kind: "PROJECT",
      stackId,
      files: [...template.filter((t) => t.role !== "EDITABLE").map((t) => ({ path: t.path, role: t.role as FileRole, content: t.content })), ...extraFiles],
      editablePaths: Object.keys(files),
      testIds: null,
      timeLimitMs: 120_000,
      memoryLimitMb: 1024,
    },
  };
}

export const projectJob = (stackId: string, files: Record<string, string>, over: Partial<LabRunRequested> = {}): LabRunRequested => ({
  attemptId: `project-test-${stackId}`,
  lessonId: "les",
  kind: "PROJECT",
  releaseId: "rel",
  contentHash: "h",
  purpose: "SUBMIT",
  runtimeId: stackId,
  source: "",
  files,
  caseIds: [],
  limits: { timeLimitMs: (stacks.get(stackId)?.timeLimitSec ?? 120) * 1000, memoryLimitMb: stacks.get(stackId)?.memoryLimitMb ?? 1024, outputLimitBytes: 4096 },
  ...over,
});

export const projectConfig = { ...testConfig, attemptTimeoutMs: 120_000 };
