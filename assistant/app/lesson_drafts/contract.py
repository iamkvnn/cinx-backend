"""Where the shared lesson-style contract files (layout metrics, glyph widths, guide, reference layouts, icon packs) are."""

import json
from functools import lru_cache
from pathlib import Path
from typing import Any

from app.core.config import settings


def contract_dir() -> Path:
    """LESSON_STYLE_CONTRACT_DIR when set. Else `contracts/lesson-style` three levels above this app: the repository's
    own folder in dev, and `/contracts/lesson-style` in the image (the Dockerfile copies it there)."""
    if settings.LESSON_STYLE_CONTRACT_DIR:
        return Path(settings.LESSON_STYLE_CONTRACT_DIR)
    return Path(__file__).resolve().parents[3] / "contracts" / "lesson-style"


@lru_cache
def load_json(name: str) -> dict[str, Any]:
    """A JSON file of the contract folder by its relative name; raises when the folder is missing."""
    return json.loads((contract_dir() / name).read_text(encoding="utf-8"))
