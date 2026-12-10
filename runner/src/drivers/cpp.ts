import type { Runtime } from "../runtimes.js";
import type { LabSignature } from "../types.js";
import { checkSignature, mapType, type DriverFiles } from "./shared.js";

const PRELUDE = `#include <bits/stdc++.h>
#include <unistd.h>
using namespace std;

struct ListNode {
    int val;
    ListNode *next;
    ListNode() : val(0), next(nullptr) {}
    ListNode(int x) : val(x), next(nullptr) {}
    ListNode(int x, ListNode *next) : val(x), next(next) {}
};

struct TreeNode {
    int val;
    TreeNode *left;
    TreeNode *right;
    TreeNode() : val(0), left(nullptr), right(nullptr) {}
    TreeNode(int x) : val(x), left(nullptr), right(nullptr) {}
    TreeNode(int x, TreeNode *left, TreeNode *right) : val(x), left(left), right(right) {}
};
`;

const DRIVER = `
struct J_ {
    int k = 0;  // 0 null, 1 bool, 2 number, 3 string, 4 array
    bool b = false;
    long long i = 0;
    double d = 0;
    string s;
    vector<J_> a;
};

static void ws_(const string& t, size_t& p) { while (p < t.size() && isspace((unsigned char)t[p])) p++; }

static void utf8_(string& o, unsigned cp) {
    if (cp < 0x80) o += (char)cp;
    else if (cp < 0x800) { o += (char)(0xC0 | (cp >> 6)); o += (char)(0x80 | (cp & 0x3F)); }
    else if (cp < 0x10000) { o += (char)(0xE0 | (cp >> 12)); o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F)); }
    else { o += (char)(0xF0 | (cp >> 18)); o += (char)(0x80 | ((cp >> 12) & 0x3F)); o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F)); }
}

static J_ parse_(const string& t, size_t& p) {
    ws_(t, p);
    J_ j;
    char c = t[p];
    if (c == '[') {
        p++; j.k = 4; ws_(t, p);
        if (t[p] == ']') { p++; return j; }
        while (true) {
            j.a.push_back(parse_(t, p));
            ws_(t, p);
            if (t[p++] == ']') return j;
        }
    }
    if (c == '"') {
        p++; j.k = 3;
        while (true) {
            char d = t[p++];
            if (d == '"') return j;
            if (d != '\\\\') { j.s += d; continue; }
            char e = t[p++];
            switch (e) {
                case 'n': j.s += '\\n'; break;
                case 't': j.s += '\\t'; break;
                case 'r': j.s += '\\r'; break;
                case 'b': j.s += '\\b'; break;
                case 'f': j.s += '\\f'; break;
                case 'u': {
                    unsigned cp = stoul(t.substr(p, 4), nullptr, 16); p += 4;
                    if (cp >= 0xD800 && cp < 0xDC00 && t[p] == '\\\\' && t[p + 1] == 'u') {
                        unsigned lo = stoul(t.substr(p + 2, 4), nullptr, 16); p += 6;
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    }
                    utf8_(j.s, cp);
                    break;
                }
                default: j.s += e;
            }
        }
    }
    if (t.compare(p, 4, "null") == 0) { p += 4; return j; }
    if (t.compare(p, 4, "true") == 0) { p += 4; j.k = 1; j.b = true; return j; }
    if (t.compare(p, 5, "false") == 0) { p += 5; j.k = 1; return j; }
    size_t start = p;
    bool integral = true;
    while (p < t.size() && strchr("+-0123456789.eE", t[p])) { if (strchr(".eE", t[p])) integral = false; p++; }
    string n = t.substr(start, p - start);
    j.k = 2;
    j.d = strtod(n.c_str(), nullptr);
    j.i = integral ? strtoll(n.c_str(), nullptr, 10) : (long long)j.d;
    return j;
}

template <class T> static T from_(const J_& j) {
    if constexpr (is_same_v<T, bool>) return j.b;
    else if constexpr (is_same_v<T, int>) return (int)j.i;
    else if constexpr (is_same_v<T, long long>) return j.i;
    else if constexpr (is_same_v<T, double>) return j.d;
    else if constexpr (is_same_v<T, string>) return j.s;
    else if constexpr (is_same_v<T, char>) return j.s.empty() ? '\\0' : j.s[0];
    else if constexpr (is_same_v<T, ListNode*>) {
        ListNode* head = nullptr;
        for (size_t i = j.a.size(); i-- > 0;) head = new ListNode((int)j.a[i].i, head);
        return head;
    } else if constexpr (is_same_v<T, TreeNode*>) {
        if (j.a.empty() || j.a[0].k == 0) return nullptr;
        TreeNode* root = new TreeNode((int)j.a[0].i);
        vector<TreeNode*> queue{root};
        size_t i = 1;
        for (size_t q = 0; q < queue.size(); q++) {
            TreeNode* node = queue[q];
            if (i < j.a.size()) {
                if (j.a[i].k != 0) { node->left = new TreeNode((int)j.a[i].i); queue.push_back(node->left); }
                i++;
            }
            if (i < j.a.size()) {
                if (j.a[i].k != 0) { node->right = new TreeNode((int)j.a[i].i); queue.push_back(node->right); }
                i++;
            }
        }
        return root;
    } else {
        T r;
        for (const J_& e : j.a) r.push_back(from_<typename T::value_type>(e));
        return r;
    }
}

static void quote_(string& o, const string& s) {
    o += '"';
    for (unsigned char ch : s) {
        switch (ch) {
            case '"': o += "\\\\\\""; break;
            case '\\\\': o += "\\\\\\\\"; break;
            case '\\n': o += "\\\\n"; break;
            case '\\r': o += "\\\\r"; break;
            case '\\t': o += "\\\\t"; break;
            default:
                if (ch < 0x20) { char buf[8]; snprintf(buf, sizeof buf, "\\\\u%04x", ch); o += buf; }
                else o += (char)ch;
        }
    }
    o += '"';
}

static void to_(string& o, bool v) { o += v ? "true" : "false"; }
static void to_(string& o, int v) { o += to_string(v); }
static void to_(string& o, long long v) { o += to_string(v); }
static void to_(string& o, double v) { char buf[64]; auto r = to_chars(buf, buf + sizeof buf, v); o.append(buf, r.ptr); }
static void to_(string& o, const string& v) { quote_(o, v); }
static void to_(string& o, char v) { quote_(o, string(1, v)); }
static void to_(string& o, ListNode* v) {
    o += '[';
    for (ListNode* n = v; n; n = n->next) { o += to_string(n->val); if (n->next) o += ','; }
    o += ']';
}
static void to_(string& o, TreeNode* v) {
    vector<TreeNode*> queue{v};
    vector<string> out;
    for (size_t q = 0; q < queue.size(); q++) {
        TreeNode* node = queue[q];
        if (!node) { out.push_back("null"); continue; }
        out.push_back(to_string(node->val));
        queue.push_back(node->left);
        queue.push_back(node->right);
    }
    while (!out.empty() && out.back() == "null") out.pop_back();
    o += '[';
    for (size_t i = 0; i < out.size(); i++) { if (i) o += ','; o += out[i]; }
    o += ']';
}
template <class T> static void to_(string& o, const vector<T>& v) {
    o += '[';
    for (size_t i = 0; i < v.size(); i++) { if (i) o += ','; to_(o, static_cast<T>(v[i])); }
    o += ']';
}

int main() {
    string in((istreambuf_iterator<char>(cin)), istreambuf_iterator<char>());
    vector<string> lines;
    { size_t s = 0; while (true) { size_t e = in.find('\\n', s); if (e == string::npos) { lines.push_back(in.substr(s)); break; } lines.push_back(in.substr(s, e - s)); s = e + 1; } }
    auto line_ = [&](size_t i) { size_t p = 0; return parse_(lines.at(i), p); };
__DECLS__
    Solution sol;
    cout.flush(); fflush(stdout);
    int saved = dup(1);
    dup2(2, 1);
    auto res = sol.__FN__(__ARGS__);
    cout.flush(); fflush(stdout);
    dup2(saved, 1);
    string o;
    to_(o, res);
    o += '\\n';
    fwrite(o.data(), 1, o.size(), stdout);
    fflush(stdout);
    return 0;
}
`;

/** C++: the prelude (headers, ListNode, TreeNode) goes before the learner's class, the driver after it. */
export function cppDriver(runtime: Runtime, sig: LabSignature, source: string): DriverFiles {
  checkSignature(sig);
  const decls = sig.params
    .map((p, i) => {
      const t = mapType(runtime, p.type);
      // every argument is a named variable, so a by-reference parameter (the catalog's byReference) binds to it
      return `    ${t} p${i} = from_<${t}>(line_(${i}));\n`;
    })
    .join("");
  const driver = DRIVER.replace("__DECLS__", () => decls.trimEnd())
    .replace("__FN__", () => sig.functionName)
    .replace("__ARGS__", () => sig.params.map((_, i) => `p${i}`).join(", "));
  // #line keeps the learner's own line numbers in compiler messages
  const prelude = `${PRELUDE}#line 1 "solution.cpp"\n`;
  return { files: { [runtime.fileName]: `${prelude}${source}\n${driver}` }, lineOffset: 0 };
}
