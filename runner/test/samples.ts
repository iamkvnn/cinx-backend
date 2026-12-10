import type { LabBundle } from "../src/types.ts";
import { DRIVER_VALUE_TYPES } from "../src/runtimes.ts";
import { catalog, programBundle } from "./fixtures.ts";

export const ALL_TYPES = [...DRIVER_VALUE_TYPES.scalars, ...DRIVER_VALUE_TYPES.arrays, ...DRIVER_VALUE_TYPES.structures];
export const FUNCTION_RUNTIMES = ["python-3.12", "node-22-js", "node-22-ts", "java-21", "cpp-gcc14"];

/** An identity function in each language, so that what comes out is what the driver parsed and printed back. */
export function identitySource(runtimeId: string, type: string): string {
  const rt = catalog.runtimes.get(runtimeId)!;
  const t = (name: string) => {
    const types = rt.types as Record<string, string>;
    const wrap = (x: string): string => (x.endsWith("[]") ? types.list.replace("{t}", wrap(x.slice(0, -2))) : types[x]);
    return wrap(name);
  };
  switch (runtimeId) {
    case "python-3.12":
      return `class Solution:\n    def f(self, x: ${t(type)}) -> ${t(type)}:\n        return x\n`;
    case "node-22-js":
      return `var f = function(x) {\n  return x;\n};\n`;
    case "node-22-ts":
      return `function f(x: ${t(type)}): ${t(type)} {\n  return x;\n};\n`;
    case "java-21":
      return `class Solution {\n    public ${t(type)} f(${t(type)} x) {\n        return x;\n    }\n}\n`;
    default:
      return `class Solution {\npublic:\n    ${t(type)} f(${t(type)}${/vector|string/.test(t(type)) ? "&" : ""} x) {\n        return x;\n    }\n};\n`;
  }
}

/** A literal and the literal the driver must print back for each value type. */
export const SAMPLES: Record<string, [string, string]> = {
  int: ["-7", "-7"],
  long: ["9007199254740991", "9007199254740991"],
  double: ["2.5", "2.5"],
  bool: ["true", "true"],
  string: ['"he said \\"hi\\"\\n"', '"he said \\"hi\\"\\n"'],
  char: ['"x"', '"x"'],
  "int[]": ["[3,1,2]", "[3,1,2]"],
  "long[]": ["[1,9007199254740991]", "[1,9007199254740991]"],
  "double[]": ["[0.5,1.25]", "[0.5,1.25]"],
  "bool[]": ["[true,false]", "[true,false]"],
  "string[]": ['["a","b c",""]', '["a","b c",""]'],
  "char[]": ['["a","b"]', '["a","b"]'],
  "int[][]": ["[[1],[2,3],[]]", "[[1],[2,3],[]]"],
  "string[][]": ['[["a"],["b","c"]]', '[["a"],["b","c"]]'],
  "char[][]": ['[["a","b"],["c"]]', '[["a","b"],["c"]]'],
  ListNode: ["[1,2,3]", "[1,2,3]"],
  TreeNode: ["[1,2,3,null,null,4,5,null]", "[1,2,3,null,null,4,5]"],
};

export const PROGRAM_HELLO: Record<string, string> = {
  "python-3.12": 'print("hello")\n',
  "node-22-js": 'console.log("hello");\n',
  "node-22-ts": 'console.log("hello");\n',
  "java-21": 'public class Main {\n    public static void main(String[] args) {\n        System.out.println("hello");\n    }\n}\n',
  "cpp-gcc14": '#include <iostream>\nint main() { std::cout << "hello\\n"; }\n',
  "postgres-16": "select 'hello' as greeting",
};

export const ROW_SUMS: Record<string, string> = {
  "python-3.12": "class Solution:\n    def rowSums(self, grid: List[List[int]]) -> List[int]:\n        return [sum(r) for r in grid]\n",
  "node-22-js": "var rowSums = function(grid) {\n  return grid.map(r => r.reduce((a, b) => a + b, 0));\n};\n",
  "node-22-ts": "function rowSums(grid: number[][]): number[] {\n  return grid.map(r => r.reduce((a, b) => a + b, 0));\n}\n",
  "java-21": "class Solution {\n    public int[] rowSums(int[][] grid) {\n        int[] r = new int[grid.length];\n        for (int i = 0; i < grid.length; i++) for (int x : grid[i]) r[i] += x;\n        return r;\n    }\n}\n",
  "cpp-gcc14": "class Solution {\npublic:\n    vector<int> rowSums(vector<vector<int>>& grid) {\n        vector<int> r;\n        for (auto& row : grid) { int s = 0; for (int x : row) s += x; r.push_back(s); }\n        return r;\n    }\n};\n",
};

export const MAX_DEPTH: Record<string, string> = {
  "python-3.12": "class Solution:\n    def maxDepth(self, root: Optional[TreeNode]) -> int:\n        return 0 if root is None else 1 + max(self.maxDepth(root.left), self.maxDepth(root.right))\n",
  "node-22-js": "var maxDepth = function(root) {\n  return root === null ? 0 : 1 + Math.max(maxDepth(root.left), maxDepth(root.right));\n};\n",
  "node-22-ts": "function maxDepth(root: TreeNode | null): number {\n  return root === null ? 0 : 1 + Math.max(maxDepth(root.left), maxDepth(root.right));\n}\n",
  "java-21": "class Solution {\n    public int maxDepth(TreeNode root) {\n        return root == null ? 0 : 1 + Math.max(maxDepth(root.left), maxDepth(root.right));\n    }\n}\n",
  "cpp-gcc14": "class Solution {\npublic:\n    int maxDepth(TreeNode* root) {\n        return root ? 1 + max(maxDepth(root->left), maxDepth(root->right)) : 0;\n    }\n};\n",
};

export const helloBundle = (runtimeId: string): LabBundle =>
  runtimeId === "postgres-16"
    ? { ...programBundle, comparator: "EXACT", sqlSetup: "create table t(id int);", cases: [{ id: "c1", input: "", expected: "greeting\nhello\n", visible: true, weight: 1 }] }
    : { ...programBundle, comparator: "EXACT", cases: [{ id: "c1", input: "", expected: "hello\n", visible: true, weight: 1 }] };

export const rowSumsBundle: LabBundle = {
  ...programBundle,
  mode: "FUNCTION",
  comparator: "VALUE",
  signature: { functionName: "rowSums", params: [{ name: "grid", type: "int[][]" }], returnType: "int[]" },
  cases: [
    { id: "c1", input: "[[1,2],[3,4]]", expected: "[3,7]", visible: true, weight: 1 },
    { id: "c2", input: "[[],[5],[1,1,1]]", expected: "[0,5,3]", visible: false, weight: 1 },
  ],
};

export const maxDepthBundle: LabBundle = {
  ...programBundle,
  mode: "FUNCTION",
  comparator: "VALUE",
  signature: { functionName: "maxDepth", params: [{ name: "root", type: "TreeNode" }], returnType: "int" },
  cases: [
    { id: "c1", input: "[3,9,20,null,null,15,7]", expected: "3", visible: true, weight: 1 },
    { id: "c2", input: "[]", expected: "0", visible: false, weight: 1 },
    { id: "c3", input: "[1,null,2,null,3]", expected: "3", visible: false, weight: 1 },
  ],
};
