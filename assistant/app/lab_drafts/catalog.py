"""What a lab draft may use: the runtimes and value types of contracts/labs/cinx-lab-runtimes.yaml.

The YAML is outside this service's image, so it is copied here; tests/test_lab_draft.py fails when the two drift.
"""

import keyword
from dataclasses import dataclass


SCALARS = ("int", "long", "double", "bool", "string", "char")
ARRAYS = ("int[]", "long[]", "double[]", "bool[]", "string[]", "char[]", "int[][]", "string[][]", "char[][]")
STRUCTURES = ("ListNode", "TreeNode")
VALUE_TYPES = frozenset((*SCALARS, *ARRAYS, *STRUCTURES))

# one literal of each type, as the prompt shows it to the model
EXAMPLES = {
    "int": "9", "long": "3000000000", "double": "2.5", "bool": "true", "string": "\"abc\"", "char": "\"a\"",
    "int[]": "[2,7,11,15]", "long[]": "[1,3000000000]", "double[]": "[1.5,2]", "bool[]": "[true,false]",
    "string[]": "[\"B2\",\"B1\"]", "char[]": "[\"a\",\"b\"]", "int[][]": "[[480,540],[600,660]]",
    "string[][]": "[[\"a\",\"b\"],[\"c\"]]", "char[][]": "[[\"1\",\"0\"],[\"0\",\"1\"]]",
    "ListNode": "[1,2,3]", "TreeNode": "[3,9,20,null,null,15,7]",
}

_JS_WORDS = frozenset(
    "await break case catch class const continue debugger default delete do else enum export extends false finally for "
    "function if implements import in instanceof interface let new null package private protected public return static "
    "super switch this throw true try typeof var void while with yield arguments eval undefined".split())
_JAVA_WORDS = frozenset(
    "abstract assert boolean break byte case catch char class const continue default do double else enum extends final "
    "finally float for goto if implements import instanceof int interface long native new package private protected "
    "public return short static strictfp super switch synchronized this throw throws transient try void volatile while "
    "true false null var record".split())
_CPP_WORDS = frozenset(
    "alignas alignof and asm auto bool break case catch char class concept const consteval constexpr continue "
    "decltype default delete do double else enum explicit export extern false float for friend goto if inline int long "
    "mutable namespace new noexcept not nullptr operator or private protected public register requires return short "
    "signed sizeof static struct switch template this throw true try typedef typeid typename union unsigned using "
    "virtual void volatile while xor".split())


@dataclass(frozen=True)
class Runtime:
    id: str
    label: str
    # prefix of a line comment, which carries the BEGIN / END SOLUTION markers
    comment: str
    # how a FUNCTION-mode solution is shaped, shown to the model
    function_shape: str
    # how the catalog's types are spelled in this language, shown to the model
    type_names: str
    keywords: frozenset[str]
    function_capable: bool = True


RUNTIMES: dict[str, Runtime] = {r.id: r for r in (
    Runtime("python-3.12", "Python 3.12", "#",
            "class Solution:\n    def <functionName>(self, <name>: <type>, ...) -> <returnType>:\n        ...",
            "int=int, long=int, double=float, bool=bool, string=str, char=str, T[]=List[T], "
            "ListNode=Optional[ListNode], TreeNode=Optional[TreeNode]",
            frozenset(keyword.kwlist)),
    Runtime("node-22-js", "JavaScript (Node 22)", "//",
            "var <functionName> = function(<names>) {\n    ...\n};",
            "int, long, double=number, bool=boolean, string and char=string, T[]=array, ListNode, TreeNode",
            _JS_WORDS),
    Runtime("node-22-ts", "TypeScript 5", "//",
            "function <functionName>(<name>: <type>, ...): <returnType> {\n    ...\n}",
            "int, long, double=number, bool=boolean, string and char=string, T[]=T[], "
            "ListNode=ListNode | null, TreeNode=TreeNode | null",
            _JS_WORDS),
    Runtime("java-21", "Java 21", "//",
            "class Solution {\n    public <returnType> <functionName>(<type> <name>, ...) {\n        ...\n    }\n}",
            "int=int, long=long, double=double, bool=boolean, string=String, char=char, T[]=T[], "
            "ListNode=ListNode, TreeNode=TreeNode",
            _JAVA_WORDS),
    Runtime("cpp-gcc14", "C++20 (GCC 14)", "//",
            "class Solution {\npublic:\n    <returnType> <functionName>(<type> <name>, ...) {\n        ...\n    }\n};",
            "int=int, long=long long, double=double, bool=bool, string=string, char=char, T[]=vector<T> "
            "(vector and string parameters by reference), ListNode=ListNode*, TreeNode=TreeNode*",
            _CPP_WORDS),
    Runtime("postgres-16", "PostgreSQL 16", "--", "", "", frozenset(), function_capable=False),
)}

MODES = ("FUNCTION", "PROGRAM")
