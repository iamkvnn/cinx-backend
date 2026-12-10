import type { Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";
import { checkSignature, countLines, type DriverFiles } from "./shared.js";

// A marker slash-star-colon-type-star-slash is a TypeScript-only annotation: kept as ": type" for TypeScript, dropped for JavaScript.
const CORE = `
class ListNode {
  val/*:number*/;
  next/*:ListNode | null*/;
  constructor(val/*:number*/ = 0, next/*:ListNode | null*/ = null) {
    this.val = val;
    this.next = next;
  }
}

class TreeNode {
  val/*:number*/;
  left/*:TreeNode | null*/;
  right/*:TreeNode | null*/;
  constructor(val/*:number*/ = 0, left/*:TreeNode | null*/ = null, right/*:TreeNode | null*/ = null) {
    this.val = val;
    this.left = left;
    this.right = right;
  }
}
`;

const DRIVER = `
function __cvt(v/*:any*/, t/*:string*/)/*:any*/ {
  if (t.endsWith("[]")) return v.map((x/*:any*/) => __cvt(x, t.slice(0, -2)));
  if (t === "ListNode") {
    let head/*:ListNode | null*/ = null;
    for (let i = v.length - 1; i >= 0; i--) head = new ListNode(v[i], head);
    return head;
  }
  if (t === "TreeNode") {
    if (v.length === 0 || v[0] === null) return null;
    const root = new TreeNode(v[0]);
    const queue/*:TreeNode[]*/ = [root];
    let i = 1;
    for (let q = 0; q < queue.length; q++) {
      const node = queue[q];
      if (i < v.length) {
        if (v[i] !== null) { node.left = new TreeNode(v[i]); queue.push(node.left); }
        i++;
      }
      if (i < v.length) {
        if (v[i] !== null) { node.right = new TreeNode(v[i]); queue.push(node.right); }
        i++;
      }
    }
    return root;
  }
  return v;
}

function __out(v/*:any*/, t/*:string*/)/*:any*/ {
  if (t.endsWith("[]")) return v.map((x/*:any*/) => __out(x, t.slice(0, -2)));
  if (t === "ListNode") {
    const r/*:any[]*/ = [];
    for (let n = v; n !== null && n !== undefined; n = n.next) r.push(n.val);
    return r;
  }
  if (t === "TreeNode") {
    const r/*:any[]*/ = [];
    const queue/*:any[]*/ = [v === undefined ? null : v];
    for (let q = 0; q < queue.length; q++) {
      const node = queue[q];
      if (node === null) { r.push(null); continue; }
      r.push(node.val);
      queue.push(node.left === undefined ? null : node.left, node.right === undefined ? null : node.right);
    }
    while (r.length > 0 && r[r.length - 1] === null) r.pop();
    return r;
  }
  return v === undefined ? null : v;
}

(function () {
  const lines/*:string[]*/ = __fs.readFileSync(0, "utf8").split("\\n");
  const types/*:string[]*/ = __TYPES__;
  const args = types.map((t/*:string*/, i/*:number*/) => __cvt(JSON.parse(lines[i]), t));
  const proc/*:any*/ = process;
  const realWrite = proc.stdout.write.bind(proc.stdout);
  proc.stdout.write = proc.stderr.write.bind(proc.stderr);
  const fn/*:any*/ = __FN__;
  const res = fn(...args);
  proc.stdout.write = realWrite;
  realWrite(JSON.stringify(__out(res, __RET__)) + "\\n");
})();
`;

function annotate(code: string, ts: boolean) {
  return code.replace(/\/\*:(.*?)\*\//g, ts ? ": $1" : "");
}

function build(runtime: Runtime, sig: LabSignature, source: string, ts: boolean): DriverFiles {
  checkSignature(sig);
  const header = `const __fs${ts ? ": any" : ""} = require("fs");\n${annotate(CORE, ts)}`;
  const driver = annotate(DRIVER, ts)
    .replace("__TYPES__", () => JSON.stringify(sig.params.map((p) => p.type)))
    .replace("__FN__", () => sig.functionName)
    .replace("__RET__", () => JSON.stringify(sig.returnType));
  return { files: { [runtime.fileName]: `${header}${source}\n${driver}` }, lineOffset: countLines(header) };
}

/** JavaScript: the learner's `var fn = function(...)` is called by a driver appended to the same file. */
export function javascriptDriver(runtime: Runtime, sig: LabSignature, source: string): DriverFiles {
  return build(runtime, sig, source, false);
}

/** TypeScript: the same driver with annotations so `tsc --strict` accepts it (the image carries @types/node for `require` and `process`). */
export function typescriptDriver(runtime: Runtime, sig: LabSignature, source: string): DriverFiles {
  return build(runtime, sig, source, true);
}
