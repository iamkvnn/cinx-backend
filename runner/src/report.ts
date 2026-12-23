import { cut } from "./results.js";
import type { LabTestResult, TestStatus } from "./types.js";

/** The contract's size for one test's message. */
export const MAX_MESSAGE_BYTES = 4096;
/** The contract's ceiling on `tests`. */
export const MAX_TESTS = 500;
const MAX_FRAMES = 5;

export interface XmlNode {
  name: string;
  attrs: Record<string, string>;
  children: XmlNode[];
  text: string;
}

const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };
const MAX_DEPTH = 64;

function decode(text: string) {
  return text.replace(/&(#x[0-9a-fA-F]+|#\d+|[a-z]+);/g, (whole, ref: string) => {
    if (ref[0] === "#") {
      const code = ref[1] === "x" ? parseInt(ref.slice(2), 16) : parseInt(ref.slice(1), 10);
      return Number.isInteger(code) && code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : "";
    }
    return ENTITIES[ref] ?? whole;
  });
}

/** Index of the `>` that closes the tag starting at `from`, skipping quoted attribute values; -1 when there is none. */
function tagEnd(xml: string, from: number) {
  let quote = "";
  for (let i = from; i < xml.length; i++) {
    const c = xml[i];
    if (quote) {
      if (c === quote) quote = "";
    } else if (c === '"' || c === "'") quote = c;
    else if (c === ">") return i;
  }
  return -1;
}

/** A small, tolerant XML reader for test reports: elements, attributes, text, CDATA, entities. Throws on a malformed document. */
export function parseXml(xml: string): XmlNode {
  const root: XmlNode = { name: "#document", attrs: {}, children: [], text: "" };
  const stack: XmlNode[] = [root];
  let i = 0;
  while (i < xml.length) {
    const lt = xml.indexOf("<", i);
    const top = stack[stack.length - 1];
    if (lt < 0) {
      top.text += decode(xml.slice(i));
      break;
    }
    if (lt > i) top.text += decode(xml.slice(i, lt));
    if (xml.startsWith("<!--", lt)) {
      const end = xml.indexOf("-->", lt + 4);
      if (end < 0) throw new Error("unterminated comment");
      i = end + 3;
    } else if (xml.startsWith("<![CDATA[", lt)) {
      const end = xml.indexOf("]]>", lt + 9);
      if (end < 0) throw new Error("unterminated CDATA");
      top.text += xml.slice(lt + 9, end);
      i = end + 3;
    } else if (xml.startsWith("<?", lt)) {
      const end = xml.indexOf("?>", lt + 2);
      if (end < 0) throw new Error("unterminated declaration");
      i = end + 2;
    } else if (xml.startsWith("<!", lt)) {
      const end = tagEnd(xml, lt + 2);
      if (end < 0) throw new Error("unterminated DOCTYPE");
      i = end + 1;
    } else if (xml.startsWith("</", lt)) {
      const end = xml.indexOf(">", lt);
      if (end < 0) throw new Error("unterminated closing tag");
      const name = xml.slice(lt + 2, end).trim();
      if (stack.length < 2 || top.name !== name) throw new Error(`closing tag ${name} does not match`);
      stack.pop();
      i = end + 1;
    } else {
      const end = tagEnd(xml, lt + 1);
      if (end < 0) throw new Error("unterminated tag");
      const selfClosing = xml[end - 1] === "/";
      const inner = xml.slice(lt + 1, selfClosing ? end - 1 : end);
      const name = /^[^\s/>]+/.exec(inner)?.[0];
      if (!name) throw new Error("a tag without a name");
      const attrs: Record<string, string> = {};
      for (const m of inner.slice(name.length).matchAll(/([^\s=]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) attrs[m[1]] = decode(m[2] ?? m[3] ?? "");
      const node: XmlNode = { name, attrs, children: [], text: "" };
      top.children.push(node);
      if (!selfClosing) {
        if (stack.length > MAX_DEPTH) throw new Error("the document is nested too deep");
        stack.push(node);
      }
      i = end + 1;
    }
  }
  if (stack.length !== 1) throw new Error("the document ends inside an element");
  if (root.children.length === 0) throw new Error("the document has no element");
  return root;
}

function collect(node: XmlNode, into: XmlNode[]) {
  if (node.name === "testcase") into.push(node);
  else for (const child of node.children) collect(child, into);
}

/** A path in a test directory, or named like a test file. */
const TEST_PATH = /(^|\/)(src\/test|tests?)\/|\.test\.|(^|\/)test_/;
const SOURCE_EXTENSIONS = [".py", ".java"];

/**
 * The test file and the name path of a testcase. Vitest names the file in `classname`; pytest and Surefire name a dotted
 * module or class there, which is matched against the project's real paths (`lab.Outer$Inner` becomes `.../lab/Outer.java`
 * and the name path `Inner > test`). An unknown classname stays as the file name.
 */
export function locate(rawClassname: string, name: string, known: ReadonlySet<string>): { file: string; namePath: string } {
  // a reporter may name the file from the work dir or from the root
  const classname = rawClassname.replace(/^(\/work\/|\.\/)+/, "");
  if (known.has(classname)) return { file: classname, namePath: name };
  const parts = classname.replaceAll("$", ".").split(".").filter(Boolean);
  for (let k = parts.length; k >= 1; k--) {
    const stem = parts.slice(0, k).join("/");
    for (const ext of SOURCE_EXTENSIONS) {
      const hits = [...known].filter((p) => p === stem + ext || p.endsWith(`/${stem}${ext}`));
      // a main class may share the test's package path; the test source wins
      const hit = hits.find((p) => TEST_PATH.test(p)) ?? hits[0];
      if (hit) return { file: hit, namePath: [...parts.slice(k), name].join(" > ") };
    }
  }
  return { file: classname || "unknown", namePath: name };
}

export interface ParsedReport {
  tests: LabTestResult[];
  /** The framework could not collect or load tests (pytest's "collection failure", or every Vitest file failing to load); the run counts as a build error. */
  collectionError: string | null;
}

const text = (node: XmlNode) => node.text.trim();

/** A Java stack trace keeps its first frames: the rest is noise to a learner. */
function trimFrames(body: string) {
  let frames = 0;
  return body.split("\n").filter((line) => !/^\s+at /.test(line) || ++frames <= MAX_FRAMES).join("\n");
}

function messageOf(node: XmlNode) {
  const attr = (node.attrs.message ?? "").trim();
  const body = trimFrames(text(node));
  const joined = !attr ? body : !body || body.includes(attr) ? body || attr : `${attr}\n${body}`;
  return joined ? cut(joined, MAX_MESSAGE_BYTES) : null;
}

/** Turns the documents of one run (one for pytest and Vitest, one per class for Surefire) into test results, in report order. */
export function parseReports(documents: string[], known: ReadonlySet<string>): ParsedReport {
  const cases: XmlNode[] = [];
  for (const doc of documents) {
    try {
      collect(parseXml(doc), cases);
    } catch {
      // a document that does not parse reports nothing; the other documents still count
    }
  }
  const seen = new Map<string, number>();
  const tests: LabTestResult[] = [];
  let collectionError: string | null = null;
  const loadFailures: string[] = [];
  for (const tc of cases) {
    const failure = tc.children.find((c) => c.name === "failure");
    const error = tc.children.find((c) => c.name === "error");
    const skipped = tc.children.find((c) => c.name === "skipped");
    let status: TestStatus = "PASSED";
    if (failure) status = "FAILED";
    else if (error) status = "ERROR";
    else if (skipped) status = "SKIPPED";
    const { file, namePath } = locate(tc.attrs.classname ?? "", tc.attrs.name ?? "", known);
    if (error?.attrs.message === "collection failure") collectionError ??= messageOf(error) ?? "collection failure";
    // Vitest reports a test file that cannot be loaded as one failed case named after the file
    if (failure && tc.attrs.name === tc.attrs.classname && known.has(file)) loadFailures.push(`${file}: ${messageOf(failure) ?? "could not be loaded"}`);
    const base = `${file}::${namePath || "(unnamed)"}`;
    const n = (seen.get(base) ?? 0) + 1;
    seen.set(base, n);
    const seconds = Number(tc.attrs.time);
    tests.push({
      testId: n === 1 ? base : `${base} #${n}`,
      file,
      name: namePath || "(unnamed)",
      status,
      timeMs: Number.isFinite(seconds) && seconds > 0 ? Math.round(seconds * 1000) : 0,
      message: messageOf(failure ?? error ?? skipped ?? { name: "", attrs: {}, children: [], text: "" }),
    });
  }
  if (!collectionError && loadFailures.length > 0 && loadFailures.length === tests.length) collectionError = ["no test file could be loaded", ...loadFailures].join("\n");
  return { tests: tests.slice(0, MAX_TESTS), collectionError };
}
