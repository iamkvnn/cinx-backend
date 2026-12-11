"""The icon library the scene writer picks from (spec ai-lesson-styles, UC-AIS-08, BR-AIS-26..28).

Packs are data: every `contracts/lesson-style/icons/*.json` (schema `pack.schema.json`) is loaded, each icon named
`pack:name` with Vietnamese and English tags. The model never types an id from memory: it is given a shortlist found by
the tags, and an id outside the library is dropped. Search ignores accents and case, so "lọc" finds a filter icon.
"""

import json
import logging
import re
import unicodedata
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Any

from app.lesson_drafts.contract import contract_dir


log = logging.getLogger(__name__)
SHORTLIST = 24
# a word this common says nothing about which icon fits
_STOP = frozenset("cac nhung mot cua trong khi duoc cho voi nay khong con the and for with from that this are "
                  "the all not you your can how use using into when what".split())
_WORD = re.compile(r"[a-z0-9]+")


def fold(text: str) -> str:
    """Lower case without accents (đ is d), so a Vietnamese word matches however it was typed."""
    plain = unicodedata.normalize("NFD", (text or "").replace("đ", "d").replace("Đ", "D"))
    return "".join(c for c in plain if not unicodedata.combining(c)).casefold()


def _words(text: str) -> list[str]:
    return _WORD.findall(fold(text))


@dataclass(frozen=True)
class Icon:
    id: str
    group: str
    vi: tuple[str, ...]
    en: tuple[str, ...]
    # the folded tags and the name: what a search reads
    tags: tuple[str, ...]

    def label(self) -> str:
        return f"{self.vi[0]} / {self.en[0]}" if self.vi and self.en else (self.vi or self.en or ("",))[0]


class IconLibrary:
    def __init__(self, icons: list[Icon]):
        self.icons = {icon.id: icon for icon in icons}

    def exists(self, icon_id: Any) -> bool:
        return isinstance(icon_id, str) and icon_id in self.icons

    def _score(self, icon: Icon, text: str, words: set[str]) -> float:
        best = hits = 0.0
        for tag in icon.tags:
            parts = tag.split()
            # text and tags are folded words joined by single spaces, so a padded substring is a whole-word match
            if f" {tag} " in text:
                # the whole tag is in the text; a longer tag is a more specific hit
                value = 4.0 + 2.0 * len(parts)
            elif any(len(p) >= 3 and p in words and p not in _STOP for p in parts):
                value = 1.0
            else:
                continue
            hits += 1
            best = max(best, value)
        return best + 0.1 * hits if best else 0.0

    def search(self, text: str, n: int = 6) -> list[Icon]:
        """The `n` icons whose tags best match `text`, best first; none when nothing matches."""
        folded = " ".join(_words(text))
        words = set(folded.split())
        if not words:
            return []
        padded = f" {folded} "
        scored = [(self._score(icon, padded, words), icon.id) for icon in self.icons.values()]
        ranked = sorted((s for s in scored if s[0] > 0), key=lambda s: (-s[0], s[1]))
        return [self.icons[icon_id] for _, icon_id in ranked[:max(0, n)]]

    def shortlist(self, texts: list[str], n: int = SHORTLIST) -> list[Icon]:
        """About `n` icons for a scene's texts: each text's best matches in turn, so every line gets a candidate."""
        per_text = [self.search(text, 4) for text in texts if (text or "").strip()]
        chosen: dict[str, Icon] = {}
        for rank in range(4):
            for found in per_text:
                if rank < len(found) and len(chosen) < n:
                    chosen.setdefault(found[rank].id, found[rank])
        return list(chosen.values())

    def clean(self, icon_ids: list[Any] | None) -> list[str | None] | None:
        """The ids as stored: one per entry, None where the id is not in the library (BR-AIS-26)."""
        if icon_ids is None:
            return None
        return [i if self.exists(i) else None for i in icon_ids]


def _icon(pack: str, raw: dict[str, Any]) -> Icon:
    name = raw["name"]
    vi, en = tuple(raw["vi"]), tuple(raw["en"])
    tags = {" ".join(_words(t)) for t in (*vi, *en, name.replace("-", " "))}
    return Icon(f"{pack}:{name}", raw.get("group") or "", vi, en, tuple(sorted(t for t in tags if t)))


def load_dir(folder: Path) -> IconLibrary:
    """Every pack file of `folder`; a file that does not read as a pack is skipped and logged, never fatal."""
    icons: list[Icon] = []
    for path in sorted(folder.glob("*.json")):
        if path.name.endswith(".schema.json"):
            continue
        try:
            pack = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(pack, dict) and "pack" not in pack:
                # the generator's own input (curated.json) lives beside the packs
                continue
            icons += [_icon(pack["pack"], raw) for raw in pack["icons"]]
        except (OSError, ValueError, KeyError, TypeError) as exc:
            log.warning("icon pack %s skipped: %s", path.name, exc)
    return IconLibrary(icons)


@lru_cache
def library() -> IconLibrary:
    """The library of the contract folder; empty when there is none, so a lesson is written without icons."""
    return load_dir(contract_dir() / "icons")


def drop_unknown(scene: dict[str, Any], icons: IconLibrary | None = None) -> dict[str, Any]:
    """The scene with every icon id the library does not have taken out: `icons` entries and columns' `icon`."""
    lib = icons or library()
    out = dict(scene)
    if out.get("icons") is not None:
        cleaned = lib.clean(list(out["icons"]))
        out["icons"] = cleaned if any(cleaned or []) else None
    if out.get("columns"):
        out["columns"] = [{**c, "icon": c.get("icon") if lib.exists(c.get("icon")) else None} if isinstance(c, dict) and "icon" in c
                          else c for c in out["columns"]]
    return out


def shortlist_text(found: list[Icon]) -> str:
    """The shortlist as the scene prompt lists it, one icon per line."""
    return "\n".join(f"- {icon.id}: {icon.label()}" for icon in found)
