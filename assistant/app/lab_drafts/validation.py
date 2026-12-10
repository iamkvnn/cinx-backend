"""Checks of a lab proposal before it is returned. The literal rules mirror cinx-web/src/shared/lib/lab-values.ts."""

import ast
import json
import math
import re
from typing import Any

from pydantic import BaseModel, Field

from app.lab_drafts.catalog import RUNTIMES, VALUE_TYPES, Runtime


MIN_CASES, MAX_CASES, VISIBLE_CASES = 6, 10, 3
MIN_HINTS, MAX_HINTS = 2, 3
MAX_PARAMS = 6
MAX_SOURCE_BYTES = 64 * 1024
MAX_INPUT_BYTES = 64 * 1024
MAX_STATEMENT_CHARS = 8000
MAX_NAME_CHARS = 80
MAX_HINT_CHARS = 500

_IDENTIFIER = re.compile(r"^[A-Za-z_][A-Za-z0-9_]{0,39}$")
_INT_LIMIT = 2 ** 31
_SAFE_LONG = 2 ** 53


class ParamOut(BaseModel):
    name: str
    type: str


class SignatureOut(BaseModel):
    functionName: str
    params: list[ParamOut]
    returnType: str


class CaseOut(BaseModel):
    name: str = ""
    input: str = ""
    visible: bool = False


class DraftOutput(BaseModel):
    """What the model writes. Loose on purpose: every rule is checked by check_draft, so one report lists all problems."""

    signature: SignatureOut | None = None
    statement: str
    solutionCode: str
    cases: list[CaseOut] = Field(max_length=40)
    hints: list[str] = Field(max_length=20)


def _is_integer(value: Any) -> bool:
    return type(value) is int or (type(value) is float and value.is_integer())


def _scalar_error(value: Any, kind: str) -> str | None:
    if kind == "int":
        return None if _is_integer(value) and -_INT_LIMIT <= value < _INT_LIMIT else "needs an int (32-bit integer)"
    if kind == "long":
        return None if _is_integer(value) and abs(value) <= _SAFE_LONG else "needs a long (integer within 2^53)"
    if kind == "double":
        ok = type(value) in (int, float) and math.isfinite(value)
        return None if ok else "needs a number"
    if kind == "bool":
        return None if type(value) is bool else "needs true or false"
    if kind == "string":
        return None if isinstance(value, str) else "needs a string in double quotes"
    return None if isinstance(value, str) and len(value) == 1 else "needs one character in double quotes"


def _value_error(value: Any, kind: str) -> str | None:
    if kind == "ListNode":
        ok = isinstance(value, list) and all(_is_integer(x) for x in value)
        return None if ok else "needs a list like [1,2,3]"
    if kind == "TreeNode":
        ok = (isinstance(value, list) and all(x is None or _is_integer(x) for x in value)
              and (not value or value[0] is not None))
        return None if ok else "needs a level-order tree like [3,9,20,null,null,15,7]"
    if kind.endswith("[][]"):
        inner = kind[:-4]
        if not isinstance(value, list) or not all(isinstance(row, list) for row in value):
            return f"needs a 2-D array {kind}"
        return next((f"elements must be {inner}" for row in value for x in row if _scalar_error(x, inner)), None)
    if kind.endswith("[]"):
        inner = kind[:-2]
        if not isinstance(value, list):
            return f"needs an array {kind}"
        return next((f"elements must be {inner}" for x in value if _scalar_error(x, inner)), None)
    return _scalar_error(value, kind)


def _reject_constant(name: str):
    raise ValueError(name)


def literal_error(text: str, kind: str) -> str | None:
    """Why `text` is not one JSON literal of the value type `kind`, or None when it is."""
    stripped = text.strip()
    if not stripped:
        return "no value"
    try:
        value = json.loads(stripped, parse_constant=_reject_constant)
    except ValueError:
        return "not valid JSON"
    return _value_error(value, kind)


def input_lines(text: str) -> list[str]:
    """One literal per parameter, blank lines ignored (argsOf in lab-values.ts)."""
    return [line.strip() for line in text.split("\n") if line.strip()]


def _signature_problems(signature: SignatureOut | None, runtime: Runtime) -> list[str]:
    if signature is None:
        return ["signature is required in FUNCTION mode"]
    problems: list[str] = []

    def identifier(name: str, what: str) -> None:
        if not _IDENTIFIER.match(name):
            problems.append(f"{what} '{name[:40]}' is not a valid identifier")
        elif name in runtime.keywords:
            problems.append(f"{what} '{name}' is a reserved word in {runtime.label}")

    identifier(signature.functionName, "function name")
    if not 1 <= len(signature.params) <= MAX_PARAMS:
        problems.append(f"the function needs 1 to {MAX_PARAMS} parameters")
    for param in signature.params:
        identifier(param.name, "parameter name")
        if param.type not in VALUE_TYPES:
            problems.append(f"parameter '{param.name[:40]}' has unknown type '{param.type[:40]}'")
    names = [p.name for p in signature.params]
    if len(set(names)) != len(names) or signature.functionName in names:
        problems.append("parameter names must be unique and differ from the function name")
    if signature.returnType not in VALUE_TYPES:
        problems.append(f"unknown return type '{signature.returnType[:40]}'")
    return problems


def _function_shape_problem(code: str, function: str, runtime: Runtime) -> str | None:
    name = re.escape(function)
    if runtime.id == "python-3.12":
        try:
            tree = ast.parse(code)
        except SyntaxError as exc:
            return f"the solution is not valid Python: {exc.msg} (line {exc.lineno})"
        for node in tree.body:
            if isinstance(node, ast.ClassDef) and node.name == "Solution":
                if any(isinstance(m, (ast.FunctionDef, ast.AsyncFunctionDef)) and m.name == function for m in node.body):
                    return None
        return f"the solution must be 'class Solution' with a method '{function}'"
    if runtime.id == "node-22-js":
        ok = re.search(rf"(?:var|let|const)\s+{name}\s*=|function\s+{name}\s*\(", code)
    elif runtime.id == "node-22-ts":
        ok = re.search(rf"function\s+{name}\s*\(", code)
    else:
        ok = re.search(r"\bclass\s+Solution\b", code) and re.search(rf"\b{name}\s*\(", code)
    return None if ok else f"the solution must define '{function}' in the shape of {runtime.label}"


def _marker_problem(code: str, runtime: Runtime) -> str | None:
    comment = re.escape(runtime.comment)
    begin = re.compile(rf"^\s*{comment}\s*BEGIN SOLUTION\s*$")
    end = re.compile(rf"^\s*{comment}\s*END SOLUTION\s*$")
    lines = code.split("\n")
    begins = [i for i, line in enumerate(lines) if begin.match(line)]
    ends = [i for i, line in enumerate(lines) if end.match(line)]
    if len(begins) != 1 or len(ends) != 1 or begins[0] >= ends[0]:
        return (f"the solution must have one '{runtime.comment} BEGIN SOLUTION' line followed by "
                f"one '{runtime.comment} END SOLUTION' line")
    if not any(line.strip() for line in lines[begins[0] + 1:ends[0]]):
        return "the part between the SOLUTION markers is empty"
    return None


def _case_problems(cases: list[CaseOut], mode: str, signature: SignatureOut | None, runtime: Runtime) -> list[str]:
    problems: list[str] = []
    if not MIN_CASES <= len(cases) <= MAX_CASES:
        problems.append(f"propose {MIN_CASES} to {MAX_CASES} cases, got {len(cases)}")
    for number, case in enumerate(cases, 1):
        if len(case.name.strip()) > MAX_NAME_CHARS:
            problems.append(f"case {number}: name is longer than {MAX_NAME_CHARS} characters")
        if len(case.input.encode("utf-8")) > MAX_INPUT_BYTES:
            problems.append(f"case {number}: input is longer than 64 KB")
        elif mode == "PROGRAM":
            if not case.input.strip() and runtime.function_capable:
                problems.append(f"case {number}: stdin is empty")
        elif signature is not None:
            lines = input_lines(case.input)
            if len(lines) != len(signature.params):
                problems.append(f"case {number}: {len(lines)} input lines for {len(signature.params)} parameters")
                continue
            for line, param in zip(lines, signature.params):
                if param.type in VALUE_TYPES and (error := literal_error(line, param.type)):
                    problems.append(f"case {number}: {param.name} ({param.type}) {error}")
    return problems


def check_draft(out: DraftOutput, mode: str, runtime_id: str) -> tuple[dict | None, list[str]]:
    """The proposal in its stored shape and no problems, or None and every problem found."""
    runtime = RUNTIMES[runtime_id]
    problems: list[str] = []
    signature = out.signature if mode == "FUNCTION" else None
    if mode == "FUNCTION":
        problems += _signature_problems(signature, runtime)
    statement, code = out.statement.strip(), out.solutionCode.strip("\n")
    if not 20 <= len(statement) <= MAX_STATEMENT_CHARS:
        problems.append(f"the statement needs 20 to {MAX_STATEMENT_CHARS} characters")
    if not code.strip() or len(code.encode("utf-8")) > MAX_SOURCE_BYTES:
        problems.append("the solution is empty or longer than 64 KB")
    elif mode == "FUNCTION" and signature is not None and _IDENTIFIER.match(signature.functionName):
        if problem := _function_shape_problem(code, signature.functionName, runtime):
            problems.append(problem)
    elif mode == "PROGRAM":
        if problem := _marker_problem(code, runtime):
            problems.append(problem)
        elif runtime.id == "python-3.12":
            try:
                ast.parse(code)
            except SyntaxError as exc:
                problems.append(f"the solution is not valid Python: {exc.msg} (line {exc.lineno})")
    problems += _case_problems(out.cases, mode, signature, runtime)
    hints = [h.strip() for h in out.hints]
    if not MIN_HINTS <= len(hints) <= MAX_HINTS or any(not h or len(h) > MAX_HINT_CHARS for h in hints):
        problems.append(f"give {MIN_HINTS} to {MAX_HINTS} non-empty hints of at most {MAX_HINT_CHARS} characters")
    if problems:
        return None, problems
    return {
        "signature": None if signature is None else {
            "functionName": signature.functionName,
            "params": [{"name": p.name, "type": p.type} for p in signature.params],
            "returnType": signature.returnType},
        "statement": statement,
        "solutionCode": code,
        # the first three are what learners see, whatever the model flagged
        "cases": [{"name": c.name.strip() or f"Test {i}", "input": c.input.strip("\n"), "visible": i <= VISIBLE_CASES}
                  for i, c in enumerate(out.cases, 1)],
        "hints": hints,
    }, []
