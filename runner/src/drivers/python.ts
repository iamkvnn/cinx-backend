import type { Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";
import { checkSignature, countLines, type DriverFiles } from "./shared.js";

const PRELUDE = `from typing import *
import sys as _sys, json as _json

class ListNode:
    def __init__(self, val=0, next=None):
        self.val = val
        self.next = next

class TreeNode:
    def __init__(self, val=0, left=None, right=None):
        self.val = val
        self.left = left
        self.right = right

`;

const HELPERS = `
def _cvt(v, t):
    if t.endswith("[]"):
        return [_cvt(x, t[:-2]) for x in v]
    if t == "ListNode":
        head = None
        for x in reversed(v):
            head = ListNode(x, head)
        return head
    if t == "TreeNode":
        if not v or v[0] is None:
            return None
        root = TreeNode(v[0])
        queue = [root]
        i = 1
        for node in queue:
            if i < len(v):
                if v[i] is not None:
                    node.left = TreeNode(v[i])
                    queue.append(node.left)
                i += 1
            if i < len(v):
                if v[i] is not None:
                    node.right = TreeNode(v[i])
                    queue.append(node.right)
                i += 1
        return root
    if t in ("int", "long"):
        return int(v)
    if t == "double":
        return float(v)
    return v

def _out(v, t):
    if t.endswith("[]"):
        return [_out(x, t[:-2]) for x in v]
    if t == "ListNode":
        r = []
        while v is not None:
            r.append(v.val)
            v = v.next
        return r
    if t == "TreeNode":
        r = []
        queue = [v]
        for node in queue:
            if node is None:
                r.append(None)
            else:
                r.append(node.val)
                queue.append(node.left)
                queue.append(node.right)
        while r and r[-1] is None:
            r.pop()
        return r
    if t in ("int", "long"):
        return int(v)
    if t == "double":
        return float(v)
    return v
`;

/** Python: the stub's class Solution is called by a driver that reads one JSON literal per parameter per line. */
export function pythonDriver(runtime: Runtime, sig: LabSignature, source: string): DriverFiles {
  checkSignature(sig);
  const types = sig.params.map((p) => JSON.stringify(p.type)).join(", ");
  const driver = `${HELPERS}
_lines = _sys.stdin.buffer.read().decode("utf-8").split("\\n")
_args = [_cvt(_json.loads(_lines[_i]), _t) for _i, _t in enumerate([${types}])]
_stdout = _sys.stdout
_sys.stdout = _sys.stderr
_res = Solution().${sig.functionName}(*_args)
_sys.stdout = _stdout
_stdout.buffer.write(_json.dumps(_out(_res, ${JSON.stringify(sig.returnType)}), separators=(",", ":"), ensure_ascii=False).encode("utf-8") + b"\\n")
_stdout.flush()
`;
  return { files: { [runtime.fileName]: `${PRELUDE}${source}\n${driver}` }, lineOffset: countLines(PRELUDE) };
}
