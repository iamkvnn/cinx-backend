"""Checks of a lab proposal before it is returned. The literal rules mirror cinx-web/src/shared/lib/lab-values.ts;
PROJECT and ENVIRONMENT rules mirror learning's LabProjectValidator and LabEnvironmentValidator."""

import ast
import json
import math
import re
from typing import Any

from pydantic import BaseModel, Field

from app.lab_drafts.catalog import (IMAGES, MAX_APP_COMMAND_CHARS, MAX_FILE_BYTES, MAX_LEARNER_SCRIPT_BYTES, MAX_PACKAGES,
                                    MAX_PROJECT_BYTES, MAX_PROJECT_FILES, MAX_RECIPE_FILE_BYTES, MAX_RECIPE_FILES,
                                    MAX_SCRIPT_BYTES, MAX_STEPS, PACKAGES, RUNTIMES, SERVICES, STACKS, VALUE_TYPES,
                                    Runtime, Stack)


MIN_CASES, MAX_CASES, VISIBLE_CASES = 6, 10, 3
# an SQL query runs once with no input, so its cases are alike: a shown one and the hidden one publishing needs
SQL_RUNTIME = "postgres-16"
MIN_HINTS, MAX_HINTS = 2, 3
MAX_PARAMS = 6
MAX_SOURCE_BYTES = 64 * 1024
MAX_INPUT_BYTES = 64 * 1024
MAX_STATEMENT_CHARS = 8000
MAX_NAME_CHARS = 80
MAX_HINT_CHARS = 500
MIN_ESTIMATED_MINUTES, MAX_ESTIMATED_MINUTES = 5, 240
MAX_PATH_CHARS = 400
MAX_TITLE_CHARS = 200
MAX_TEXT_BYTES = 64 * 1024

_FILE_ROLES = ("EDITABLE", "READ_ONLY", "VISIBLE_TEST", "HIDDEN_TEST")
_RECIPE_PATH = re.compile(r"[A-Za-z0-9._@+-]+(/[A-Za-z0-9._@+-]+)*")
_APP_DIR = re.compile(r"[A-Za-z0-9._/-]+")
# a marker comment in any syntax learning derives a starter from
_MARKER = r"^\s*(?://|#|--|<!--)\s*{}\b"
_BEGIN = re.compile(_MARKER.format("BEGIN SOLUTION"))
_END = re.compile(_MARKER.format("END SOLUTION"))
# STANDARD machines give nobody root
_SUDO = re.compile(r"(?:^|[;&|(])[ \t]*sudo\s", re.MULTILINE)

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
    sql = runtime.id == SQL_RUNTIME
    cases = [CaseOut(), CaseOut()] if sql else out.cases
    if not sql:
        problems += _case_problems(cases, mode, signature, runtime)
    hints = [h.strip() for h in out.hints]
    # "..." is a reply that never wrote its hints, and its statement is usually the model's own notes
    if not MIN_HINTS <= len(hints) <= MAX_HINTS or any(not h.strip(".… ") or len(h) > MAX_HINT_CHARS for h in hints):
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
        "cases": [{"name": c.name.strip() or f"Test {i}", "input": c.input.strip("\n"), "visible": i <= (1 if sql else VISIBLE_CASES)}
                  for i, c in enumerate(cases, 1)],
        "hints": hints,
    }, []


class FileOut(BaseModel):
    path: str
    role: str
    content: str


class ProjectOutput(BaseModel):
    statement: str
    files: list[FileOut] = Field(max_length=MAX_PROJECT_FILES)
    hints: list[str] = Field(max_length=20)
    estimatedMinutes: int


class ServiceOut(BaseModel):
    id: str
    learnerEditable: bool = True
    boot: bool = True
    learnerRestarts: bool = True


class RecipeFileOut(BaseModel):
    path: str
    content: str
    executable: bool = False


class AppOut(BaseModel):
    command: str
    dir: str = ""
    port: int | None = None


class RecipeOut(BaseModel):
    packages: list[str] = Field(default_factory=list, max_length=100)
    services: list[ServiceOut] = Field(default_factory=list, max_length=20)
    files: list[RecipeFileOut] = Field(default_factory=list, max_length=100)
    learnerScript: str = ""
    app: AppOut | None = None


class StepOut(BaseModel):
    title: str
    body: str
    checkScript: str
    solveScript: str
    hints: list[str] = Field(default_factory=list, max_length=20)


class EnvironmentOutput(BaseModel):
    statement: str
    recipe: RecipeOut
    steps: list[StepOut] = Field(max_length=40)
    estimatedMinutes: int


def _size(text: str) -> int:
    return len(text.encode("utf-8"))


def _statement_problems(statement: str, minutes: int) -> list[str]:
    problems: list[str] = []
    if not 20 <= len(statement) <= MAX_STATEMENT_CHARS:
        problems.append(f"the statement needs 20 to {MAX_STATEMENT_CHARS} characters")
    if not MIN_ESTIMATED_MINUTES <= minutes <= MAX_ESTIMATED_MINUTES:
        problems.append(f"estimatedMinutes must be from {MIN_ESTIMATED_MINUTES} to {MAX_ESTIMATED_MINUTES}")
    return problems


def _path_problem(path: str) -> str | None:
    if not path.strip() or len(path) > MAX_PATH_CHARS:
        return f"a path needs 1 to {MAX_PATH_CHARS} characters"
    if path.startswith("/") or "\\" in path or any(ord(c) < 32 or ord(c) == 127 for c in path):
        return "must be a relative path with / separators"
    if any(part in ("", ".", "..") for part in path.split("/")):
        return "must not contain empty, . or .. segments"
    return None


def _marked(content: str) -> bool:
    """At least one complete BEGIN/END SOLUTION region with something in it, and no marker left unpaired."""
    lines = content.split("\n")
    start, regions = None, 0
    for i, line in enumerate(lines):
        if _BEGIN.match(line):
            if start is not None:
                return False
            start = i
        elif _END.match(line):
            if start is None or not any(x.strip() for x in lines[start + 1:i]):
                return False
            start, regions = None, regions + 1
    return start is None and regions > 0


def _test_file_problems(path: str, content: str, stack: Stack) -> list[str]:
    problems: list[str] = []
    # under jsdom `URL` is the page's, which node's fs refuses: the whole test file fails to load
    if re.search(r"readFileSync\(\s*new\s+URL\(", content):
        problems.append(f"file '{path}': read project files by their path from the project root, such as "
                        "readFileSync('index.html', 'utf8'), not through new URL")
    if not re.fullmatch(stack.test_path, path):
        problems.append(f"file '{path}': the stack's test command does not run a test at this path")
    return problems


def _python_problems(path: str, content: str) -> list[str]:
    if path.endswith(".py"):
        try:
            ast.parse(content)
        except SyntaxError as exc:
            return [f"file '{path}' is not valid Python: {exc.msg} (line {exc.lineno})"]
    return []


def _file_problems(file: FileOut, stack: Stack) -> list[str]:
    """What is wrong with one file the lab brings."""
    path, content = file.path, file.content
    problems: list[str] = []
    if file.role not in _FILE_ROLES:
        problems.append(f"file '{path}': role must be one of {', '.join(_FILE_ROLES)}")
    if _size(content) > MAX_FILE_BYTES:
        problems.append(f"file '{path}' is larger than {MAX_FILE_BYTES // 1024} KB")
    # a page or a stylesheet may be handed over whole; code may not, its starter would be the solution
    if file.role == "EDITABLE" and not _marked(content) and not path.endswith((".css", ".html")):
        problems.append(f"file '{path}': an EDITABLE file needs BEGIN SOLUTION / END SOLUTION comment lines around "
                        "the code learners write")
    if file.role.endswith("_TEST"):
        problems.extend(_test_file_problems(path, content, stack))
    problems.extend(_python_problems(path, content))
    return problems


def _layout_problems(kept: list[dict], seen: set[str], stack: Stack) -> list[str]:
    """What is wrong with the files taken together."""
    problems: list[str] = []
    everything = seen | set(stack.stack_files)
    for path in sorted(seen):
        parts = path.split("/")
        if any("/".join(parts[:i]) in everything for i in range(1, len(parts))):
            problems.append(f"file '{path}' sits under a path that is itself a file")
    if kept and not any(f["role"] == "EDITABLE" and _marked(f["solution"]) for f in kept):
        problems.append("mark at least one EDITABLE file with BEGIN SOLUTION / END SOLUTION around what learners write")
    for role in ("EDITABLE", "VISIBLE_TEST", "HIDDEN_TEST"):
        if not any(f["role"] == role for f in kept):
            problems.append(f"the project needs at least one {role} file")
    return problems


def _project_files(files: list[FileOut], stack: Stack) -> tuple[list[dict], list[str]]:
    problems: list[str] = []
    kept: list[dict] = []
    seen: set[str] = set()
    total = 0
    for file in files:
        path, content = file.path, file.content
        if problem := _path_problem(path):
            problems.append(f"file '{path[:80]}': {problem}")
            continue
        if path in stack.stack_files:
            # learning restores these; an unchanged echo is dropped, a change is refused
            if content.strip() not in ("", stack.stack_files[path].strip()):
                problems.append(f"file '{path}' belongs to the stack: leave it out")
            continue
        if path in seen:
            problems.append(f"file '{path}' is listed twice")
        seen.add(path)
        total += _size(content)
        problems.extend(_file_problems(file, stack))
        kept.append({"path": path, "role": file.role, "solution": content, "starter": None, "starterEdited": False})
    if total > MAX_PROJECT_BYTES:
        problems.append(f"the files are larger than {MAX_PROJECT_BYTES // 1024} KB in all")
    problems.extend(_layout_problems(kept, seen, stack))
    return kept, problems


def check_project(out: ProjectOutput, stack_id: str) -> tuple[dict | None, list[str]]:
    statement = out.statement.strip()
    files, file_problems = _project_files(out.files, STACKS[stack_id])
    problems = _statement_problems(statement, out.estimatedMinutes) + file_problems
    hints = [h.strip() for h in out.hints]
    if not MIN_HINTS <= len(hints) <= MAX_HINTS or any(not h or len(h) > MAX_HINT_CHARS for h in hints):
        problems.append(f"give {MIN_HINTS} to {MAX_HINTS} non-empty hints of at most {MAX_HINT_CHARS} characters")
    if problems:
        return None, problems
    return {"statement": statement, "files": files, "hints": hints, "estimatedMinutes": out.estimatedMinutes}, []


def _app_dir(value: str | None) -> str:
    """The runner takes only a clean folder: the work dir itself is "", never "." or "./"."""
    folder = (value or "").strip().rstrip("/")
    while folder.startswith("./"):
        folder = folder[2:]
    return "" if folder == "." else folder


def _service_problems(recipe: RecipeOut, image_id: str) -> list[str]:
    problems: list[str] = []
    seen: set[str] = set()
    for entry in recipe.services:
        service = SERVICES.get(entry.id)
        if service is None:
            problems.append(f"service '{entry.id[:40]}' is not in the allowed list")
        elif service.images and image_id not in service.images:
            problems.append(f"service '{entry.id}' is not offered on the image {image_id}")
        if entry.id in seen:
            problems.append(f"service '{entry.id[:40]}' is listed twice")
        seen.add(entry.id)
    return problems


def _relative(folder: str, path_shape: re.Pattern, forbidden: tuple[str, ...]) -> bool:
    return bool(path_shape.fullmatch(folder)) and not any(x in forbidden for x in folder.split("/"))


def _recipe_file_problems(recipe: RecipeOut) -> list[str]:
    problems: list[str] = []
    if len(recipe.files) > MAX_RECIPE_FILES:
        problems.append(f"at most {MAX_RECIPE_FILES} recipe files")
    paths: set[str] = set()
    for file in recipe.files:
        path = file.path
        if len(path) > 200 or not _relative(path, _RECIPE_PATH, (".", "..")):
            problems.append(f"recipe file '{path[:80]}' must be a relative path inside the work dir")
        elif path in paths:
            problems.append(f"recipe file '{path}' is listed twice")
        paths.add(path)
        if _size(file.content) > MAX_RECIPE_FILE_BYTES:
            problems.append(f"recipe file '{path[:80]}' is larger than {MAX_RECIPE_FILE_BYTES // 1024} KB")
    return problems


def _app_problems(app) -> list[str]:
    if not app:
        return []
    problems: list[str] = []
    if not app.command.strip() or len(app.command) > MAX_APP_COMMAND_CHARS or "\n" in app.command or "\r" in app.command:
        problems.append(f"app.command must be one line of 1 to {MAX_APP_COMMAND_CHARS} characters")
    folder = _app_dir(app.dir)
    if folder and not _relative(folder, _APP_DIR, ("", ".", "..")):
        problems.append("app.dir must be a relative folder of the work dir")
    if app.port is not None and not 1 <= app.port <= 65535:
        problems.append("app.port must be from 1 to 65535")
    return problems


def _recipe_problems(recipe: RecipeOut, packages: list[str], image_id: str) -> list[str]:
    problems = [f"package '{p[:40]}' is not in the allowed list" for p in packages if p not in PACKAGES]
    if len(packages) > MAX_PACKAGES:
        problems.append(f"at most {MAX_PACKAGES} packages")
    problems.extend(_service_problems(recipe, image_id))
    problems.extend(_recipe_file_problems(recipe))
    if _size(recipe.learnerScript) > MAX_LEARNER_SCRIPT_BYTES:
        problems.append(f"learnerScript is larger than {MAX_LEARNER_SCRIPT_BYTES // 1024} KB")
    if _SUDO.search(recipe.learnerScript):
        problems.append("learnerScript cannot use sudo: nobody is root")
    problems.extend(_app_problems(recipe.app))
    return problems


def _script_problems(number: int, step: StepOut) -> list[str]:
    problems: list[str] = []
    for name, script in (("checkScript", step.checkScript), ("solveScript", step.solveScript)):
        if not script.strip() or _size(script) > MAX_SCRIPT_BYTES:
            problems.append(f"step {number}: {name} is empty or longer than {MAX_SCRIPT_BYTES // 1024} KB")
        elif _SUDO.search(script):
            problems.append(f"step {number}: {name} cannot use sudo: nobody is root")
    return problems


def _one_step_problems(number: int, step: StepOut) -> list[str]:
    problems: list[str] = []
    if not step.title.strip() or len(step.title.strip()) > MAX_TITLE_CHARS:
        problems.append(f"step {number}: title needs 1 to {MAX_TITLE_CHARS} characters")
    if not step.body.strip() or _size(step.body) > MAX_TEXT_BYTES:
        problems.append(f"step {number}: body is empty or longer than 64 KB")
    problems.extend(_script_problems(number, step))
    if len(step.hints) > MAX_HINTS or any(len(h) > MAX_HINT_CHARS for h in step.hints):
        problems.append(f"step {number}: at most {MAX_HINTS} hints of at most {MAX_HINT_CHARS} characters")
    return problems


def _step_problems(steps: list[StepOut]) -> list[str]:
    if not 1 <= len(steps) <= MAX_STEPS:
        return [f"give 1 to {MAX_STEPS} steps, got {len(steps)}"]
    return [problem for number, step in enumerate(steps, 1) for problem in _one_step_problems(number, step)]


def check_environment(out: EnvironmentOutput, image_id: str) -> tuple[dict | None, list[str]]:
    assert image_id in IMAGES
    statement = out.statement.strip()
    recipe = out.recipe
    packages = list(dict.fromkeys(recipe.packages))
    if recipe.app:
        recipe.app.dir = _app_dir(recipe.app.dir)
    problems = (_statement_problems(statement, out.estimatedMinutes) + _recipe_problems(recipe, packages, image_id)
                + _step_problems(out.steps))
    if problems:
        return None, problems
    return {
        "statement": statement,
        "recipe": {
            "packages": packages,
            "services": [s.model_dump() for s in recipe.services],
            "files": [f.model_dump() for f in recipe.files],
            "learnerScript": recipe.learnerScript,
            "app": recipe.app.model_dump() if recipe.app else None,
        },
        "steps": [{"id": f"step-{i}", "title": s.title.strip(), "body": s.body.strip(), "checkScript": s.checkScript,
                   "solveScript": s.solveScript, "hints": [h.strip() for h in s.hints if h.strip()]}
                  for i, s in enumerate(out.steps, 1)],
        "estimatedMinutes": out.estimatedMinutes,
    }, []
