// Builds an icon pack from curated.json: node build.mjs <lucide-react package dir>
// Reads each curated icon's SVG nodes from the pinned lucide-react build and writes lucide.json beside this file.
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const TAGS = new Set(["path", "circle", "rect", "line", "polyline", "polygon", "ellipse"]);
const ATTRS = new Set(["d", "cx", "cy", "r", "rx", "ry", "x", "y", "width", "height", "x1", "y1", "x2", "y2", "points"]);
const here = import.meta.dirname;
const lucide = process.argv[2];
if (!lucide) throw new Error("usage: node build.mjs <lucide-react package dir>");

const pkg = JSON.parse(await readFile(join(lucide, "package.json"), "utf8"));
const curated = JSON.parse(await readFile(join(here, "curated.json"), "utf8"));
const seen = new Set();
const icons = [];
for (const entry of curated.icons) {
  if (seen.has(entry.name)) throw new Error(`curated twice: ${entry.name}`);
  seen.add(entry.name);
  const file = join(lucide, "dist", "esm", "icons", `${entry.name}.mjs`);
  const { __iconData } = await import(pathToFileURL(file).href).catch(() => {
    throw new Error(`not in lucide-react ${pkg.version}: ${entry.name}`);
  });
  const nodes = __iconData.node.map(([tag, attrs]) => {
    if (!TAGS.has(tag)) throw new Error(`${entry.name}: unsupported element ${tag}`);
    return [tag, Object.fromEntries(Object.entries(attrs).filter(([key]) => ATTRS.has(key)).map(([k, v]) => [k, String(v)]))];
  });
  icons.push({ name: entry.name, group: entry.group, vi: entry.vi, en: entry.en, nodes });
}
const pack = {
  pack: "lucide",
  version: 1,
  source: { name: "Lucide", package: "lucide-react", version: pkg.version, license: pkg.license, url: "https://lucide.dev" },
  viewBox: 24,
  stroke: true,
  icons,
};
await writeFile(join(here, "lucide.json"), JSON.stringify(pack) + "\n");
console.log(`lucide.json: ${icons.length} icons from lucide-react ${pkg.version}`);
