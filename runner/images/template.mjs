// Writes the template tree of one stack of contracts/labs/cinx-lab-stacks.yaml into a directory (build.sh feeds it to the Java images).
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parse } from "yaml";

const [stackId, outDir] = process.argv.slice(2);
const here = dirname(fileURLToPath(import.meta.url));
const doc = parse(readFileSync(resolve(here, "../../contracts/labs/cinx-lab-stacks.yaml"), "utf8"));
const stack = doc.stacks.find((s) => s.id === stackId);
if (!stack) throw new Error(`no stack ${stackId} in the catalog`);
for (const file of stack.template) {
  const target = join(outDir, file.path);
  mkdirSync(dirname(target), { recursive: true });
  writeFileSync(target, file.content);
}
