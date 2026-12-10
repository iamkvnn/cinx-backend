import json
from typing import Any


def extract_json_text(text: str) -> str:
    """The JSON object inside a model answer: code fences removed, then the span from the first `{` to the last `}`."""
    cleaned = text.replace("```json", "").replace("```", "").strip()
    if cleaned.startswith("{") and cleaned.endswith("}"):
        return cleaned
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start != -1 and end != -1 and end > start:
        return cleaned[start:end + 1]
    return cleaned


def parse_json_object(text: str) -> dict[str, Any] | None:
    """The object a model answer carries, or None when it holds none (an array or a scalar is not one)."""
    for candidate in (text, extract_json_text(text)):
        try:
            parsed = json.loads(candidate)
        except json.JSONDecodeError:
            continue
        return parsed if isinstance(parsed, dict) else None
    return None
