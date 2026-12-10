"""What the model is told when a tool call's arguments do not fit the tool.

pydantic-ai sends the raw validation errors as a JSON object. A small model then repairs one field per attempt and
runs out of attempts, so the errors are put in plain lines that end with what to do.
"""

from typing import Any

from pydantic import ValidationError
from pydantic_ai import ModelRetry, RunContext
from pydantic_ai.capabilities import AbstractCapability

MAX_PROBLEMS = 8


def explain(errors: list[dict[str, Any]]) -> str:
    lines = []
    for error in errors[:MAX_PROBLEMS]:
        where = "".join(f"[{step}]" if isinstance(step, int) else f".{step}" for step in error.get("loc", ())).lstrip(".")
        sent = error.get("input")
        # a missing field next to the names that were sent instead is usually a field under another name
        named = f" (you sent: {', '.join(map(str, sent))})" if error.get("type") == "missing" and isinstance(sent, dict) else ""
        lines.append(f"- {where or 'arguments'}: {error.get('msg')}{named}")
    return (f"{len(errors)} problem(s) with the arguments:\n" + "\n".join(lines)
            + "\n\nFix every one of these in a single call, using the exact field names of the tool, and call it again.")


class ReadableToolErrors(AbstractCapability[Any]):
    """Turns a schema mismatch into a plain correction; a tool's own `ModelRetry` already is one and passes through."""

    async def on_tool_validate_error(self, ctx: RunContext[Any], *, call, tool_def, args, error):
        if isinstance(error, ValidationError):
            raise ModelRetry(explain(error.errors(include_url=False, include_context=False))) from error
        raise error
