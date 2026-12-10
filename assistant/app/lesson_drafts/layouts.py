"""Which page variant a scene uses: a slot of its kind, chosen from what the scene says (BR-AIS-18, 30).

A scene's `layout` is `slot-N`, the N-th variant of its kind in the layout set that applies to it, or the id of a variant
an author picked. The scene writer reads the applicable variants (name and `useWhen`) and picks N with the scene; code
only falls back to slot-1. The set that applies is the lesson's own, else the course's, else family A's.
"""

import re
from functools import lru_cache
from typing import Any

from app.lesson_drafts.contract import load_json


SLOT = re.compile(r"^slot-([1-9][0-9]*)$")
FALLBACK = "slot-1"
KINDS = ("title", "bullets", "code", "compare", "takeaway")
# family A's variants as the writer reads them when no set applies (the file is the reference; this is the last resort)
FAMILY_A_HINTS: dict[str, list[dict[str, Any]]] = {
    "title": [{"id": "a-split", "name": "split", "useWhen": "a title with a short subtitle; a calm opening"},
              {"id": "a-centred", "name": "centred", "useWhen": "a short title that reads well centred"}],
    "bullets": [{"id": "a-list", "name": "list", "useWhen": "three to six points read in order"},
                {"id": "a-spotlight", "name": "spotlight", "useWhen": "two to four points worth a card each"}],
    "code": [{"id": "a-wide", "name": "wide", "useWhen": "code of more than four lines or long lines"},
             {"id": "a-beside", "name": "beside", "useWhen": "short code with a notice worth reading beside it"}],
    "compare": [{"id": "a-columns", "name": "columns", "useWhen": "two sides with two to four items each"},
                {"id": "a-table", "name": "table", "useWhen": "two sides with many short items"}],
    "takeaway": [{"id": "a-card", "name": "card", "useWhen": "a closing of up to three numbered points"},
                 {"id": "a-tiles", "name": "tiles", "useWhen": "three ideas to remember, one each"}],
}


def slot_name(n: int) -> str:
    return f"slot-{n}"


def slot_of(layout: str | None) -> int | None:
    """N of `slot-N`, or None for anything else (an author's id, a family-A name, nothing)."""
    found = SLOT.match(layout or "")
    return int(found.group(1)) if found else None


def hints_of(layout_set: dict[str, Any] | None) -> dict[str, list[dict[str, Any]]] | None:
    """What the scene writer needs of a layout set: per kind, each variant's id, name, `useWhen` and whether it has an
    illustration region. None when there is no set."""
    found = {}
    for kind, variants in ((layout_set or {}).get("variants") or {}).items():
        rows = [{"id": v["id"], "name": v.get("name") or v["id"], "useWhen": v.get("useWhen") or "",
                 "illustration": any(r.get("role") == "illustration" for r in v.get("regions") or [])}
                for v in variants or [] if isinstance(v, dict) and v.get("id")]
        if rows:
            found[kind] = rows
    return found or None


@lru_cache
def family_a_hints() -> dict[str, list[dict[str, Any]]]:
    """Family A's variants with their `useWhen`, from the contract's reference file; the built-in text when it is missing."""
    try:
        file = load_json("layouts/family-a.json")
    except (OSError, ValueError):
        return FAMILY_A_HINTS
    found = hints_of(file)
    return found if found and all(kind in found for kind in KINDS) else FAMILY_A_HINTS


def applicable(lesson_set: dict[str, Any] | None,
               course_hints: dict[str, list[dict[str, Any]]] | None) -> dict[str, list[dict[str, Any]]]:
    """The variants per kind a scene may take: the lesson's set, else the course's, else family A's. A kind the set
    has no variants for takes family A's."""
    chosen = hints_of(lesson_set) or course_hints or {}
    return {kind: chosen.get(kind) or family_a_hints()[kind] for kind in KINDS}


def slot_for(n: int | None, count: int) -> str:
    """`slot-N` when N is one of the kind's `count` variants; else the fallback."""
    return slot_name(n) if isinstance(n, int) and not isinstance(n, bool) and 1 <= n <= count else FALLBACK


def settle_slot(layout: str | None, options: list[dict[str, Any]], illustrated: bool) -> str | None:
    """Keep the page and the picture in step: a scene with no illustration whose slot has an illustration region takes
    the first slot that has none (an empty region is a hole in the page); a scene with an illustration whose slot has no
    region takes the first slot that has one. Anything else is returned unchanged."""
    n = slot_of(layout)
    if n is None or not 1 <= n <= len(options) or bool(options[n - 1].get("illustration")) == illustrated:
        return layout
    other = next((i + 1 for i, o in enumerate(options) if bool(o.get("illustration")) == illustrated), None)
    return slot_name(other) if other else layout
