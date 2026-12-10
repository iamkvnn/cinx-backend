import type { Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";
import { checkSignature, mapType, type DriverFiles } from "./shared.js";

const MAIN_PREFIX = `import java.io.*;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.*;

class ListNode {
    int val;
    ListNode next;
    ListNode() {}
    ListNode(int val) { this.val = val; }
    ListNode(int val, ListNode next) { this.val = val; this.next = next; }
}

class TreeNode {
    int val;
    TreeNode left;
    TreeNode right;
    TreeNode() {}
    TreeNode(int val) { this.val = val; }
    TreeNode(int val, TreeNode left, TreeNode right) { this.val = val; this.left = left; this.right = right; }
}

public class Main {
    static String text;
    static int pos;

    static void ws() { while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++; }

    static Object parse() {
        ws();
        char c = text.charAt(pos);
        if (c == '[') {
            pos++;
            List<Object> list = new ArrayList<>();
            ws();
            if (text.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(parse());
                ws();
                char d = text.charAt(pos++);
                if (d == ']') return list;
            }
        }
        if (c == '"') {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char d = text.charAt(pos++);
                if (d == '"') return sb.toString();
                if (d != '\\\\') { sb.append(d); continue; }
                char e = text.charAt(pos++);
                switch (e) {
                    case 'n': sb.append('\\n'); break;
                    case 't': sb.append('\\t'); break;
                    case 'r': sb.append('\\r'); break;
                    case 'b': sb.append('\\b'); break;
                    case 'f': sb.append('\\f'); break;
                    case 'u': sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16)); pos += 4; break;
                    default: sb.append(e);
                }
            }
        }
        if (text.startsWith("null", pos)) { pos += 4; return null; }
        if (text.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
        if (text.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
        int start = pos;
        while (pos < text.length() && "+-0123456789.eE".indexOf(text.charAt(pos)) >= 0) pos++;
        String n = text.substring(start, pos);
        if (n.matches("-?\\\\d+")) return Long.parseLong(n);
        return Double.parseDouble(n);
    }

    static Object conv(Object j, Class<?> c) {
        if (c == int.class) return ((Number) j).intValue();
        if (c == long.class) return ((Number) j).longValue();
        if (c == double.class) return ((Number) j).doubleValue();
        if (c == boolean.class) return (Boolean) j;
        if (c == String.class) return (String) j;
        if (c == char.class) return ((String) j).charAt(0);
        if (c == ListNode.class) {
            List<?> v = (List<?>) j;
            ListNode head = null;
            for (int i = v.size() - 1; i >= 0; i--) head = new ListNode(((Number) v.get(i)).intValue(), head);
            return head;
        }
        if (c == TreeNode.class) {
            List<?> v = (List<?>) j;
            if (v.isEmpty() || v.get(0) == null) return null;
            TreeNode root = new TreeNode(((Number) v.get(0)).intValue());
            List<TreeNode> queue = new ArrayList<>();
            queue.add(root);
            int i = 1;
            for (int q = 0; q < queue.size(); q++) {
                TreeNode node = queue.get(q);
                if (i < v.size()) {
                    if (v.get(i) != null) { node.left = new TreeNode(((Number) v.get(i)).intValue()); queue.add(node.left); }
                    i++;
                }
                if (i < v.size()) {
                    if (v.get(i) != null) { node.right = new TreeNode(((Number) v.get(i)).intValue()); queue.add(node.right); }
                    i++;
                }
            }
            return root;
        }
        List<?> v = (List<?>) j;
        Object arr = Array.newInstance(c.getComponentType(), v.size());
        for (int i = 0; i < v.size(); i++) Array.set(arr, i, conv(v.get(i), c.getComponentType()));
        return arr;
    }

    static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': sb.append("\\\\\\""); break;
                case '\\\\': sb.append("\\\\\\\\"); break;
                case '\\n': sb.append("\\\\n"); break;
                case '\\r': sb.append("\\\\r"); break;
                case '\\t': sb.append("\\\\t"); break;
                default:
                    if (ch < 0x20) sb.append(String.format("\\\\u%04x", (int) ch)); else sb.append(ch);
            }
        }
        sb.append('"');
    }

    static void write(StringBuilder sb, Object o) {
        if (o == null) { sb.append("null"); return; }
        if (o instanceof Boolean || o instanceof Integer || o instanceof Long) { sb.append(o); return; }
        if (o instanceof Double d) { sb.append(d); return; }
        if (o instanceof String s) { quote(sb, s); return; }
        if (o instanceof Character ch) { quote(sb, String.valueOf(ch)); return; }
        if (o instanceof ListNode) {
            sb.append('[');
            for (ListNode n = (ListNode) o; n != null; n = n.next) {
                sb.append(n.val);
                if (n.next != null) sb.append(',');
            }
            sb.append(']');
            return;
        }
        if (o instanceof TreeNode) {
            List<Integer> out = new ArrayList<>();
            List<TreeNode> queue = new ArrayList<>();
            queue.add((TreeNode) o);
            for (int q = 0; q < queue.size(); q++) {
                TreeNode node = queue.get(q);
                if (node == null) { out.add(null); continue; }
                out.add(node.val);
                queue.add(node.left);
                queue.add(node.right);
            }
            while (!out.isEmpty() && out.get(out.size() - 1) == null) out.remove(out.size() - 1);
            write(sb, out);
            return;
        }
        if (o instanceof List<?> l) {
            sb.append('[');
            for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(','); write(sb, l.get(i)); }
            sb.append(']');
            return;
        }
        int n = Array.getLength(o);
        sb.append('[');
        for (int i = 0; i < n; i++) { if (i > 0) sb.append(','); write(sb, Array.get(o, i)); }
        sb.append(']');
    }

    public static void main(String[] args) throws Exception {
        String[] lines = new String(System.in.readAllBytes(), StandardCharsets.UTF_8).split("\\n", -1);
        Object[] v = new Object[__COUNT__];
        for (int i = 0; i < v.length; i++) { text = lines[i]; pos = 0; v[i] = parse(); }
`;

const MAIN_SUFFIX = `        PrintStream real = new PrintStream(new FileOutputStream(FileDescriptor.out), false, "UTF-8");
        System.setOut(System.err);
        Object res = new Solution().__FN__(__ARGS__);
        StringBuilder sb = new StringBuilder();
        write(sb, res);
        real.print(sb.append('\\n'));
        real.flush();
    }
}
`;

/** Java: the learner writes Solution.java; Main.java holds the driver, a small JSON parser and ListNode/TreeNode. */
export function javaDriver(runtime: Runtime, sig: LabSignature, source: string): DriverFiles {
  checkSignature(sig);
  const decls = sig.params
    .map((p, i) => {
      const t = mapType(runtime, p.type);
      return `        ${t} p${i} = (${t}) conv(v[${i}], ${t}.class);\n`;
    })
    .join("");
  const main =
    MAIN_PREFIX.replace("__COUNT__", String(sig.params.length)) +
    decls +
    MAIN_SUFFIX.replace("__FN__", sig.functionName).replace("__ARGS__", sig.params.map((_, i) => `p${i}`).join(", "));
  return { files: { [runtime.fileName]: source, [runtime.programFileName]: main }, lineOffset: 0 };
}
