"""The check a layout set passes before it is applied (spec ai-lesson-styles, BR-AIS-21..23, 29).

The set is data on a 24 x 12 page grid (`contracts/lesson-style/style-spec.schema.json` › `layoutSet`, numbers in
`layout-metrics.json`); a set without `grid` is the older 12 x 6 and is read by scaling every cell by two. The check reads
the shape, then the rules: cells inside the grid (a decor shape with `bleed` may run past the edge), text never over other
text, text over an illustration or a strong decor shape only on a surface, the roles each kind needs, limits, rotation and
layers, variants per kind with a `useWhen`, unique ids, and a text-fit estimate that puts the course's own text into
every region at the smallest type size (a rotated region on its unrotated box). A cell one past the grid edge is pulled
back inside; every other fault is returned for the writer to fix once. The estimate uses average glyph widths per font,
not a layout engine: the renderer shrinks text to the same minimum and flags what still overflows. Contrast stays
learning's.
"""

import copy
import math
import re
import uuid
from dataclasses import dataclass, field
from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError, model_validator

from app.lesson_drafts.contract import load_json
from app.lesson_drafts.layouts import SLOT
from app.lesson_drafts.schemas import FAMILY_A


KINDS = ("title", "bullets", "code", "compare", "takeaway")
# the page is 16:9; lengths are fractions of its height, so its width is this many heights
PAGE_ASPECT = 16 / 9
# a variant on one of these pages needs a surface under small text: white on the brand is only checked at 3:1 (learning
# checks white on deep at 4.5, which a body size needs)
LOW_CONTRAST_PAGES = ("brand",)
MAX_PER_KIND_SAMPLES = 8
MAX_PROBLEMS = 12
# regions that carry no text of the scene: they may sit under text that has a surface
PICTURE_ROLES = ("illustration",)
# decor fills and gradient targets that colour a text region too strongly to read on without a surface
STRONG_FILLS = ("brand", "deep", "accent")
# a text region counts as sitting over a decor shape when the shape covers at least this share of it
FAINT = 0.3
COVER_SHARE = 0.1
COVER_SAMPLES = (10, 8)

Step = Literal["display", "h1", "h2", "body", "caption"]
Surface = Literal["none", "card", "tint", "outline", "brand", "deep", "accent"]
Role = Literal["heading", "subtitle", "lines", "code", "notice", "columns", "logo", "illustration", "quote", "label"]
DECOR_TURN = 45
Fill = Literal["brand", "accent", "soft", "line", "deep", "surface"]
# decor shapes a pattern can fill
PATTERNED = ("rect", "band", "polygon")


class _Model(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Cell(_Model):
    col: int = Field(ge=1, le=24)
    row: int = Field(ge=1, le=12)
    colSpan: int = Field(ge=1, le=24)
    rowSpan: int = Field(ge=1, le=12)


class Items(_Model):
    flow: Literal["stack", "grid"]
    columns: int | None = Field(default=None, ge=1, le=4, description="grid only.")
    marker: Literal["none", "number", "dot", "icon"] | None = None
    surface: Surface | None = None
    gap: Literal["tight", "normal", "loose"] | None = None


class Region(_Model):
    role: Role
    at: Cell
    step: Step | None = None
    align: Literal["start", "center", "end"] | None = None
    valign: Literal["start", "center", "end"] | None = None
    surface: Surface | None = None
    tone: Literal["default", "brand", "muted"] | None = None
    items: Items | None = None
    layer: int | None = Field(default=None, ge=0, le=5, description="Stacking order, higher on top.")
    rotate: float | None = Field(default=None, ge=-45, le=45, description="Degrees; the limit is in the metrics.")
    emphasis: Literal["frame", "selected", "underline"] | None = Field(
        default=None, description="Marks the page's focal point in the accent role; one region per page.")


class Gradient(_Model):
    to: Literal["brand", "accent", "soft", "line", "deep", "surface", "bg"]
    angle: float | None = Field(default=None, ge=0, le=360)


class GlyphSpec(_Model):
    source: Literal["sceneNumber", "headingWord", "literal"]
    text: str | None = Field(default=None, min_length=1, max_length=3, description="literal: up to three characters.")


class Pattern(_Model):
    kind: Literal["grid", "dots", "stripes", "diagonal"]
    scale: int | None = Field(default=None, ge=1, le=4, description="1 fine to 4 coarse; 2 when absent.")


class Decor(_Model):
    shape: Literal["rect", "circle", "line", "band", "polygon", "path", "glyph", "motif"]
    at: Cell
    bleed: bool | None = None
    fill: Fill | None = Field(default=None, description="Required except for a motif, which keeps its own roles.")
    opacity: float | None = Field(default=None, ge=0.05, le=1)
    points: str | None = Field(default=None, max_length=300, pattern=r"^[0-9. ,]+$",
                               description="polygon: x,y pairs in the shape's own 0-100 box.")
    d: str | None = Field(default=None, max_length=600, pattern=r"^[MLHVCSQTAZmlhvcsqtaz0-9 ,.\-]+$",
                          description="path: SVG path data in the shape's own 0-100 box.")
    gradient: Gradient | None = None
    rotate: float | None = Field(default=None, ge=-DECOR_TURN, le=DECOR_TURN)
    glyph: GlyphSpec | None = Field(default=None, description="glyph: what the large type says.")
    pattern: Pattern | None = Field(default=None, description="rect, band, polygon: a pattern in the fill role.")

    @model_validator(mode="after")
    def _fill_unless_motif(self) -> "Decor":
        if self.fill is None and self.shape != "motif":
            raise ValueError(f"a {self.shape} decor needs a fill")
        return self


class VariantBody(_Model):
    """What a variant says besides its id: the layout writer returns this for a scene's own page."""

    name: str = Field(min_length=1, max_length=40)
    useWhen: str = Field(min_length=1, max_length=120, description=(
        "When this variant suits a scene, in one line: name the content (\"four short points\"), not the look."))
    background: Literal["bg", "surface", "soft", "brand", "deep"] | None = None
    regions: list[Region] = Field(min_length=1, max_length=10)
    decor: list[Decor] | None = Field(default=None, max_length=8)


class Variant(VariantBody):
    id: str = Field(pattern=r"^[a-z][a-z0-9-]{1,30}$")


Variants6 = Annotated[list[Variant], Field(min_length=1, max_length=6)]


class Variants(_Model):
    title: Variants6
    bullets: Variants6
    code: Variants6
    compare: Variants6
    takeaway: Variants6


class LayoutSetDraft(_Model):
    """What the layout writer returns: the set without the id and the grid, which code gives."""

    name: str = Field(min_length=1, max_length=60)
    variants: Variants


class Grid(_Model):
    cols: Literal[12, 24]
    rows: Literal[6, 12]


class LayoutSet(LayoutSetDraft):
    id: str = Field(max_length=36)
    grid: Grid | None = None


def new_set_id() -> str:
    return "cozx-" + uuid.uuid4().hex[:8]


def new_page_id() -> str:
    return "pg-" + uuid.uuid4().hex[:8]


def metrics() -> dict[str, Any]:
    return load_json("layout-metrics.json")


def grid_size(m: dict[str, Any]) -> tuple[int, int]:
    """(columns, rows) of the grid new sets use."""
    return m["fineGrid"]["cols"], m["fineGrid"]["rows"]


@dataclass
class Checked:
    """The set (or variant) as it will be stored (small faults clamped, an old grid scaled), what was clamped, and what
    is still wrong."""

    layout_set: dict[str, Any] | None
    problems: list[str] = field(default_factory=list)
    clamped: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not self.problems and self.layout_set is not None


# ---- the course's text -------------------------------------------------------------------------------------------

DEFAULT_SAMPLE: list[dict[str, Any]] = [
    {"kind": "title", "heading": "Chỉ mục trong cơ sở dữ liệu", "lines": ["Dành cho người mới học SQL"]},
    {"kind": "bullets", "heading": "Khi nào nên đánh chỉ mục",
     "lines": ["Cột thường xuyên xuất hiện trong WHERE", "Cột dùng để nối hai bảng", "Cột dùng để sắp xếp kết quả",
               "Không đánh chỉ mục cho bảng quá nhỏ"]},
    {"kind": "code", "heading": "Truy vấn lọc theo cột",
     "lines": ["Chú ý điều kiện lọc ở mệnh đề WHERE"],
     "code": "SELECT name, price\nFROM products\nWHERE category_id = 7\n  AND price > 100000\nORDER BY price DESC\nLIMIT 20;"},
    {"kind": "compare", "heading": "Có và không có chỉ mục", "lines": [],
     "columns": [{"title": "Có chỉ mục", "items": ["Tìm kiếm nhanh", "Ghi dữ liệu chậm hơn", "Tốn thêm bộ nhớ"]},
                 {"title": "Không có chỉ mục", "items": ["Quét toàn bộ bảng", "Ghi dữ liệu nhanh", "Không tốn thêm bộ nhớ"]}]},
    {"kind": "takeaway", "heading": "Ghi nhớ",
     "lines": ["Chỉ mục giúp đọc nhanh hơn", "Mỗi chỉ mục làm chậm việc ghi", "Đọc EXPLAIN trước khi đánh chỉ mục"]},
]


def sample_of(scenes: list[dict[str, Any]] | None) -> list[dict[str, Any]]:
    """The scenes a set is fitted to: the course's own, the longest of each kind (a kind it has none of takes the
    default sample's)."""
    by_kind: dict[str, list[dict[str, Any]]] = {kind: [] for kind in KINDS}
    for scene in scenes or []:
        if scene.get("kind") in by_kind and (scene.get("heading") or "").strip():
            by_kind[scene["kind"]].append(scene)

    def weight(scene: dict[str, Any]) -> int:
        return (len(scene.get("heading") or "") + sum(len(x) for x in scene.get("lines") or [])
                + len(scene.get("code") or "")
                + sum(len(c.get("title") or "") + sum(len(i) for i in c.get("items") or [])
                      for c in scene.get("columns") or []))

    out: list[dict[str, Any]] = []
    for kind in KINDS:
        own = sorted(by_kind[kind], key=weight, reverse=True)[:MAX_PER_KIND_SAMPLES]
        out += own or [s for s in DEFAULT_SAMPLE if s["kind"] == kind]
    return out


# ---- geometry ---------------------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Box:
    w: float
    h: float


def _grid(m: dict[str, Any]) -> tuple[float, float]:
    """The width of a column and the height of a row, in page heights."""
    g = m["grid"]
    cols, rows = grid_size(m)
    inner_w = PAGE_ASPECT * (1 - g["left"] - g["right"])
    inner_h = 1 - g["top"] - g["bottom"]
    return ((inner_w - (cols - 1) * g["gutter"]) / cols, (inner_h - (rows - 1) * g["gutter"]) / rows)


def cell_box(m: dict[str, Any], at: dict[str, int]) -> Box:
    col_w, row_h = _grid(m)
    gutter = m["grid"]["gutter"]
    return Box(at["colSpan"] * col_w + (at["colSpan"] - 1) * gutter, at["rowSpan"] * row_h + (at["rowSpan"] - 1) * gutter)


def _pad(m: dict[str, Any], surface: str | None) -> float:
    return m["itemPadding"].get(surface or "none", 0.0)


def _glyph(font: str, weight: int) -> float:
    widths = load_json("glyph-widths.json")
    table = widths.get(font) or widths["jakarta"]
    return table.get(str(weight)) or table[min(table, key=lambda k: abs(int(k) - weight))]


def wrapped_lines(text: str, chars_per_line: float) -> int:
    """How many lines a text takes at `chars_per_line`: greedy by word, a word longer than a line is broken."""
    room = max(1, math.floor(chars_per_line))
    count, used = 1, 0
    for word in (text or "").split():
        if used and used + 1 + len(word) <= room:
            used += 1 + len(word)
            continue
        if used:
            count += 1
        count += math.ceil(len(word) / room) - 1
        used = len(word) % room or room
    return count


# a code label against the code: cinx-web draws it in the sans face at 0.62 em with about 2.2 em of margin and padding,
# which is half a code character per label character plus four characters (frame-parts.tsx › CodeBlock)
LABEL_RATIO = 0.5
LABEL_EXTRA = 4


# the part whose style adds room around a region of this role (components.json › `takes`, shares of the page height)
ROOM_PARTS = {"heading": "heading", "code": "code", "lines": "list"}


def room_of(components: dict[str, Any] | None) -> dict[str, dict[str, float]]:
    """What the course's heading, code and list styles take from the regions of their role. A part with no style, or one
    the library does not have, takes what the default style takes (BR-AIS-42)."""
    library = load_json("components.json")
    room: dict[str, dict[str, float]] = {}
    for role, part in ROOM_PARTS.items():
        styles = {style["id"]: style for style in library[part]["styles"]}
        style = styles.get((components or {}).get(part)) or styles[library[part]["default"]]
        room[role] = dict(style.get("takes") or {})
    return room


class _Fit:
    """Text heights of one region at the smallest size. `components` are the course's part styles: a heading with a
    kicker, a terminal bar or a gutter, or a list with large numerals takes room the text then does not have."""

    def __init__(self, m: dict[str, Any], font: str, components: dict[str, Any] | None = None):
        self.m, self.font = m, font
        self.scale = m["minScale"]
        self.room = room_of(components)

    def region_box(self, region: dict[str, Any], box: Box) -> Box:
        """The part of the region's cells its text has: the heading's and the code's own room taken off."""
        take = self.room.get(region["role"], {}) if region["role"] in ("heading", "code") else {}
        return Box(max(box.w - take.get("left", 0.0), 1e-6), max(box.h - take.get("top", 0.0) - take.get("bottom", 0.0), 1e-6))

    def takes_room(self, region: dict[str, Any]) -> bool:
        role = region["role"]
        if role in ("heading", "code"):
            return any(self.room[role].values())
        items = region.get("items") or {}
        return role == "lines" and self.marker_width(items) > self.m["markerWidth"].get(items.get("marker") or "none", 0.0)

    def marker_width(self, items: dict[str, Any]) -> float:
        width = self.m["markerWidth"].get(items.get("marker") or "none", 0.0)
        # large numerals widen only the numbered marker of a lines region (cinx-web `Marker`)
        if items.get("marker") == "number":
            return max(width, self.room["lines"].get("marker", 0.0))
        return width

    def step(self, region: dict[str, Any]) -> tuple[float, float, int]:
        name = region.get("step") or self.m["defaultStep"].get(region["role"], "body")
        spec = self.m["steps"][name]
        return spec["size"] * self.scale, spec["lineHeight"], spec["weight"]

    def text_height(self, text: str, width: float, region: dict[str, Any]) -> float:
        size, line_height, weight = self.step(region)
        chars = width / (size * _glyph(self.font, weight))
        return wrapped_lines(text, chars) * size * line_height

    def item_heights(self, texts: list[str], width: float, region: dict[str, Any], padding: float, marker: float) -> list[float]:
        return [self.text_height(t, width - 2 * padding - marker, region) + 2 * padding for t in texts]

    def needed(self, region: dict[str, Any], scene: dict[str, Any], avail: Box) -> tuple[float, str]:
        """(the height the scene's text needs in the region, or a width fault's size; what it is the text of)."""
        m, role = self.m, region["role"]
        pad = _pad(m, region.get("surface"))
        width, items = avail.w - 2 * pad, region.get("items") or {}
        if role == "label":
            # a label is a chip that hugs its text: its surface pads the sides, not the height
            text = scene.get("label") or ""
            return self.text_height(text, width, region), text[:50]
        if role in ("heading", "subtitle", "notice", "quote"):
            if role == "heading":
                text = scene.get("heading")
            else:
                text = (scene.get("lines") or [""])[0]
            return self.text_height(text or "", width, region) + 2 * pad, (text or "")[:50]
        if role == "code":
            lines = (scene.get("code") or "").rstrip().split("\n")
            size, _, weight = self.step(region)
            longest = max(lines, key=len, default="")
            # a highlight's label sits at the end of its line, in smaller type: it needs room too
            labelled = [len(lines[st["line"]]) + LABEL_EXTRA + LABEL_RATIO * len(st.get("label") or "")
                        for st in scene.get("steps") or [] if st.get("action") == "focus" and st.get("label")
                        and 0 <= st.get("line", -1) < len(lines)]
            wide = max([len(longest), *labelled]) * size * _glyph("mono", weight)
            height = len(lines) * size * m["codeLineHeight"] + 2 * pad
            # a line wider than the block is not wrapped: it cannot be shown
            return (height if wide <= width else math.inf, longest[:50])
        gap = m["gap"][items.get("gap") or "normal"]
        surface_pad = _pad(m, items.get("surface"))
        marker = self.marker_width(items) if role == "lines" else m["markerWidth"].get(items.get("marker") or "none", 0.0)
        if role == "lines":
            texts = list(scene.get("lines") or [])
            return self._flow(texts, width, region, items, gap, surface_pad, marker), (max(texts, key=len, default=""))[:50]
        if role == "columns":
            return self._columns(scene.get("columns") or [], width, region, items, gap, surface_pad, marker), \
                max((c.get("title") or "" for c in scene.get("columns") or []), key=len, default="")[:50]
        return 0.0, ""

    def _flow(self, texts: list[str], width: float, region: dict[str, Any], items: dict[str, Any], gap: float,
              pad: float, marker: float) -> float:
        n = items.get("columns") or 1 if items.get("flow") == "grid" else 1
        n = max(1, min(n, len(texts) or 1))
        item_w = (width - (n - 1) * gap) / n
        heights = self.item_heights(texts, item_w, region, pad, marker)
        rows = [max(heights[i:i + n]) for i in range(0, len(heights), n)]
        return sum(rows) + gap * max(0, len(rows) - 1)

    def _columns(self, columns: list[dict[str, Any]], width: float, region: dict[str, Any], items: dict[str, Any],
                 gap: float, pad: float, marker: float) -> float:
        n = items.get("columns") or 1 if items.get("flow") == "grid" else 1
        n = max(1, min(n, len(columns) or 1))
        col_w = (width - (n - 1) * gap) / n
        tight = self.m["gap"]["tight"]
        heights = []
        for column in columns:
            texts = list(column.get("items") or [])
            body = self.item_heights(texts, col_w, region, pad, marker) if texts else []
            title = self.text_height(column.get("title") or "", col_w - 2 * pad, region)
            heights.append(2 * pad + title + (tight if body else 0) + sum(h - 2 * pad for h in body) + tight * max(0, len(body) - 1))
        rows = [max(heights[i:i + n]) for i in range(0, len(heights), n)]
        return sum(rows) + gap * max(0, len(rows) - 1)


MAX_GRID_LOOP = 256  # bounds the search loops: the grid size is read from a file


def code_room(scenes: list[dict[str, Any]] | None, font: str = "jakarta",
              components: dict[str, Any] | None = None) -> tuple[int, int]:
    """(columns, rows) the smallest code region needs to hold the course's code at the body step, shrunk to the minimum:
    told to the writer up front, so it does not have to guess what the check will refuse. The room the course's code
    style takes (a terminal's title bar, a gutter) is counted."""
    m = metrics()
    fit = _Fit(m, font, components)
    region = {"role": "code", "step": "body"}
    codes = [s for s in sample_of(scenes) if s["kind"] == "code"]
    if not codes:
        return 1, 1
    grid_cols, grid_rows = grid_size(m)
    for cols in range(1, min(grid_cols, MAX_GRID_LOOP) + 1):
        width = fit.region_box(region, Box(cell_box(m, {"col": 1, "row": 1, "colSpan": cols, "rowSpan": 1}).w, 10.0)).w
        if all(fit.needed(region, scene, Box(width, 10.0))[0] != math.inf for scene in codes):
            break
    for rows in range(1, min(grid_rows, MAX_GRID_LOOP) + 1):
        box = fit.region_box(region, cell_box(m, {"col": 1, "row": 1, "colSpan": cols, "rowSpan": rows}))
        if all(fit.needed(region, scene, box)[0] <= box.h for scene in codes):
            break
    return cols, rows


# ---- the rules --------------------------------------------------------------------------------------------------

def _end(at: dict[str, int]) -> tuple[int, int]:
    return at["col"] + at["colSpan"] - 1, at["row"] + at["rowSpan"] - 1


def _overlap(a: dict[str, int], b: dict[str, int]) -> bool:
    (a_c, a_r), (b_c, b_r) = _end(a), _end(b)
    return a["col"] <= b_c and b["col"] <= a_c and a["row"] <= b_r and b["row"] <= a_r


def _clamp(at: dict[str, int], cols: int, rows: int) -> tuple[dict[str, int], str | None]:
    """The cell pulled back inside the grid when it is one cell past an edge; else it is returned unchanged, with
    what is wrong."""
    end_c, end_r = _end(at)
    over_c, over_r = max(0, end_c - cols), max(0, end_r - rows)
    if not over_c and not over_r:
        return at, None
    if over_c > 1 or over_r > 1 or (over_c and at["colSpan"] <= over_c) or (over_r and at["rowSpan"] <= over_r):
        return at, f"ends at column {end_c} and row {end_r}; the grid is {cols} columns by {rows} rows"
    fixed = {**at, "colSpan": at["colSpan"] - over_c, "rowSpan": at["rowSpan"] - over_r}
    return fixed, "clamped"


def _where(kind: str, variant: dict[str, Any], what: str) -> str:
    return f"{kind} variant {variant['id']}: {what}"


def _effective_step(m: dict[str, Any], region: dict[str, Any]) -> str:
    return region.get("step") or m["defaultStep"].get(region["role"], "body")


def _has_surface(region: dict[str, Any]) -> bool:
    items = region.get("items") or {}
    return (region.get("surface") or "none") != "none" or (items.get("surface") or "none") != "none"


def _is_text(region: dict[str, Any]) -> bool:
    return region["role"] not in PICTURE_ROLES


def _strong(shape: dict[str, Any], page: str) -> bool:
    """A decor shape too strong to read text on: a strong fill (or gradient end) above 0.3 opacity. On a dark page
    brand and deep stay within the page's own range, so only the accent is strong there."""
    colours = {shape.get("fill"), (shape.get("gradient") or {}).get("to")}
    strong = set(STRONG_FILLS) - ({"brand", "deep"} if page in ("brand", "deep") else set())
    return bool(colours & strong) and (shape.get("opacity") or 1.0) > FAINT


def _inside(shape: dict[str, Any], x: float, y: float) -> bool:
    """Whether the point (in cell units of the grid) is under the shape; a path counts by its cell."""
    at = shape["at"]
    left, top = at["col"] - 1, at["row"] - 1
    u, v = (x - left) / at["colSpan"], (y - top) / at["rowSpan"]
    if not (0 <= u < 1 and 0 <= v < 1):
        return False
    if shape["shape"] == "circle":
        return (u - 0.5) ** 2 + (v - 0.5) ** 2 <= 0.25
    if shape["shape"] == "polygon":
        nums = _numbers(shape.get("points") or "")
        pts = list(zip(nums[0::2], nums[1::2]))
        px, py, hit = u * 100, v * 100, False
        for (x1, y1), (x2, y2) in zip(pts, pts[1:] + pts[:1]):
            if (y1 > py) != (y2 > py) and px < (x2 - x1) * (py - y1) / (y2 - y1) + x1:
                hit = not hit
        return hit
    return True


def _covered(at: dict[str, int], shape: dict[str, Any]) -> float:
    """The share of the region's cells the shape lies over, by sampling: a slanted polygon or a circle covers less of
    its cell than a rectangle does."""
    nx, ny = COVER_SAMPLES
    hits = 0
    for i in range(nx):
        for j in range(ny):
            x = at["col"] - 1 + (i + 0.5) * at["colSpan"] / nx
            y = at["row"] - 1 + (j + 0.5) * at["rowSpan"] / ny
            hits += _inside(shape, x, y)
    return hits / (nx * ny)


def _numbers(text: str) -> list[float]:
    return [float(n) for n in re.findall(r"-?\d+(?:\.\d+)?", text or "")]


def _geometry_rules(kind: str, variant: dict[str, Any], decor: list[dict[str, Any]], problems: list[str]) -> None:
    """A polygon's points and a path's numbers stay inside the shape's own 0-100 box."""
    for shape in decor:
        if shape["shape"] == "polygon":
            nums = _numbers(shape.get("points") or "")
            if len(nums) < 6 or len(nums) % 2:
                problems.append(_where(kind, variant, "a polygon needs at least three x,y points"))
            elif any(not 0 <= n <= 100 for n in nums):
                problems.append(_where(kind, variant, "a polygon's points must lie in the 0-100 box"))
        elif shape["shape"] == "path" and any(not -100 <= n <= 200 for n in _numbers(shape.get("d") or "")):
            problems.append(_where(kind, variant, "a path's numbers must lie in the 0-100 box"))


def _stray(shape: dict[str, Any], has_motif: bool | None) -> str | None:
    """Why a decor shape could never draw (None when it can)."""
    if shape["shape"] == "polygon" and not shape.get("points") or shape["shape"] == "path" and not shape.get("d"):
        return f"a {shape['shape']} with no geometry dropped"
    glyph = shape.get("glyph")
    if shape["shape"] == "glyph" and (not glyph or glyph["source"] == "literal" and not glyph.get("text")):
        return "a glyph with nothing to say dropped"
    if shape.get("pattern") and shape["shape"] not in PATTERNED:
        return f"a {shape['shape']} cannot have a pattern: dropped"
    if shape["shape"] == "motif" and has_motif is False:
        return "a motif decor dropped: the course has no motif"
    return None


def _drop_strays(m: dict[str, Any], kind: str, variant: dict[str, Any], clamped: list[str],
                 has_motif: bool | None = None) -> None:
    """Drops what could never draw: a polygon with no points, a path with no `d`, a glyph with no text, a pattern on a
    shape that cannot have one, a motif the course does not have, a region for text the kind never has. Each is noted
    as clamped; sending a whole set back for them cost a retry and often a new fault."""
    decor = variant.get("decor") or []
    kept = []
    for shape in decor:
        why = _stray(shape, has_motif)
        if why:
            clamped.append(_where(kind, variant, why))
        else:
            kept.append(shape)
    if "decor" in variant:
        variant["decor"] = kept
    allowed = m["allowedRoles"][kind]
    for region in [r for r in variant["regions"] if r["role"] not in allowed]:
        clamped.append(_where(kind, variant, f"a {kind} scene has no {region['role']}: that region dropped"))
    variant["regions"] = [r for r in variant["regions"] if r["role"] in allowed]


def _variant_rules(m: dict[str, Any], kind: str, variant: dict[str, Any], problems: list[str], clamped: list[str],
                   has_motif: bool | None = None) -> None:
    cols, rows = grid_size(m)
    _drop_strays(m, kind, variant, clamped, has_motif)
    regions, decor = variant["regions"], variant.get("decor") or []
    for part, label in [*((r, f"{r['role']} region") for r in regions), *((d, f"{d['shape']} decor") for d in decor)]:
        if part.get("bleed") and "shape" in part:
            # a bleeding shape starts inside the grid and may run past its edge, to the page edge
            continue
        fixed, note = _clamp(part["at"], cols, rows)
        if note == "clamped":
            clamped.append(_where(kind, variant, f"{label} pulled back inside the grid"))
            part["at"] = fixed
        elif note:
            problems.append(_where(kind, variant, f"{label} {note}"))
    if len(regions) > m["maxRegions"]:
        problems.append(_where(kind, variant, f"{len(regions)} regions; at most {m['maxRegions']}"))
    if len(decor) > m["maxDecor"]:
        problems.append(_where(kind, variant, f"{len(decor)} decor shapes; at most {m['maxDecor']}"))
    _geometry_rules(kind, variant, decor, problems)
    for name, shape in (("motif", "motif"), ("glyph", "glyph")):
        count, limit = sum(d["shape"] == shape for d in decor), m[name]["perPage"]
        if count > limit:
            problems.append(_where(kind, variant, f"{count} {name} decor shapes; at most {limit} per page"))
    emphasised = [r["role"] for r in regions if r.get("emphasis")]
    if len(emphasised) > 1:
        problems.append(_where(kind, variant, f"{len(emphasised)} regions have an emphasis ({', '.join(emphasised)}); "
                                              "one per page marks the focal point"))

    roles = [r["role"] for r in regions]
    for role in m["requiredRoles"][kind]:
        if role not in roles and not any(other in roles for other in m.get("standsIn", {}).get(role, ())):
            problems.append(_where(kind, variant, f"no {role} region, which a {kind} scene needs"))
    for role in sorted(set(roles)):
        if roles.count(role) > 1:
            problems.append(_where(kind, variant, f"{roles.count(role)} {role} regions; one per role"))

    for region in regions:
        turn = region.get("rotate")
        if turn is not None and abs(turn) > m["maxRotate"]:
            problems.append(_where(kind, variant, f"the {region['role']} region turns {turn:g} degrees; at most {m['maxRotate']}"))
        if turn and region["role"] in ("code", "lines", "columns"):
            problems.append(_where(kind, variant, f"the {region['role']} region is turned: never turn body text or code"))
        if region.get("items") and region["role"] not in ("lines", "columns"):
            problems.append(_where(kind, variant, f"items belong on lines and columns, not on {region['role']}"))

    for i, a in enumerate(regions):
        for b in regions[i + 1:]:
            if not _overlap(a["at"], b["at"]):
                continue
            if _is_text(a) and _is_text(b):
                problems.append(_where(kind, variant, f"the {a['role']} and {b['role']} regions overlap: text over text"))
            elif not (_has_surface(a) if _is_text(a) else _has_surface(b)):
                text = a if _is_text(a) else b
                problems.append(_where(kind, variant, f"the {text['role']} text sits over the illustration: text over "
                                                      "an illustration needs a surface"))

    page = variant.get("background") or "bg"
    for region in regions:
        if region["role"] in ("code", "logo", *PICTURE_ROLES):
            continue
        step = _effective_step(m, region)
        small = step in ("body", "caption")
        if page in LOW_CONTRAST_PAGES and small and not _has_surface(region):
            problems.append(_where(kind, variant, f"the {region['role']} text at {step} size sits straight on a {page} "
                                                  "page: give the region or its items a surface (card, tint, outline)"))
        if region.get("tone") == "brand" and small:
            problems.append(_where(kind, variant, f"the {region['role']} region has brand tone at {step} size: brand "
                                                  "tone is for headings"))
        if not _has_surface(region):
            for shape in decor:
                # a motif keeps its own colours, so it counts as strong unless it is faint
                motif = shape["shape"] == "motif" and (shape.get("opacity") or 1.0) > FAINT
                # a motif is small: it counts when most of it sits inside the text's region, however wide that is
                under = _covered(shape["at"], {"shape": "rect", "at": region["at"]}) if motif else _covered(region["at"], shape)
                if (motif or _strong(shape, page)) and under >= COVER_SHARE:
                    what = "the motif" if motif else f"a {shape['fill']} {shape['shape']}"
                    problems.append(_where(kind, variant, f"the {region['role']} text sits over {what}: "
                                                          "text over decor needs a surface"))
                    break


def _fit(m: dict[str, Any], kind: str, variant: dict[str, Any], sample: list[dict[str, Any]], font: str,
         problems: list[str], components: dict[str, Any] | None = None) -> None:
    fit = _Fit(m, font, components)
    scenes = [s for s in sample if s["kind"] == kind]
    # a quote shows the first line large; the lines region beside it shows the rest
    quoted = any(r["role"] == "quote" for r in variant["regions"])
    for region in variant["regions"]:
        if region["role"] in ("logo", *PICTURE_ROLES):
            continue
        box = fit.region_box(region, cell_box(m, region["at"]))
        worst: tuple[float, str] | None = None
        for scene in scenes:
            if region["role"] == "label" and not scene.get("label"):
                continue
            shown = {**scene, "lines": (scene.get("lines") or [])[1:]} if quoted and region["role"] == "lines" else scene
            need, text = fit.needed(region, shown, box)
            if worst is None or need > worst[0]:
                worst = (need, text)
        if worst is not None and worst[0] > box.h + 1e-9:
            size = f"{region['at']['colSpan']} columns by {region['at']['rowSpan']} rows"
            how = ("is wider than the region" if math.isinf(worst[0])
                   else f"needs {worst[0] / box.h:.1f} times the region's height")
            size += f", less the room the course's {ROOM_PARTS[region['role']]} style takes" if fit.takes_room(region) else ""
            problems.append(_where(kind, variant, f"the {region['role']} region ({size}) cannot hold the course's text "
                                                  f"at the smallest size: \"{worst[1]}\" {how}. "
                                                  "Give it more cells or a smaller type step"))


def _scaled(at: dict[str, int]) -> dict[str, int]:
    """A cell of the 12 x 6 grid on the 24 x 12 one."""
    return {"col": 2 * (at["col"] - 1) + 1, "row": 2 * (at["row"] - 1) + 1, "colSpan": 2 * at["colSpan"],
            "rowSpan": 2 * at["rowSpan"]}


def _upgraded(data: dict[str, Any]) -> dict[str, Any]:
    """The set on the 24 x 12 grid: a set without a grid (or with 12 x 6) is read by scaling every cell by two."""
    cols, rows = grid_size(metrics())
    if (data.get("grid") or {}).get("cols") == cols:
        return data
    for variants in data["variants"].values():
        for variant in variants:
            for part in [*variant["regions"], *(variant.get("decor") or [])]:
                part["at"] = _scaled(part["at"])
    return {**data, "grid": {"cols": cols, "rows": rows}}


def _filled(raw: dict[str, Any]) -> dict[str, Any]:
    """An older set (no 24 x 12 grid) with a `useWhen` on every variant: before it existed the variant's name says the
    most, so it stands in. A new set is returned as it is; a missing `useWhen` there is the writer's fault."""
    if (raw.get("grid") or {}).get("cols") == grid_size(metrics())[0] or not isinstance(raw.get("variants"), dict):
        return raw
    filled = copy.deepcopy(raw)
    for variants in filled["variants"].values():
        for variant in variants if isinstance(variants, list) else []:
            if isinstance(variant, dict) and not variant.get("useWhen") and variant.get("name"):
                variant["useWhen"] = str(variant["name"])[:120]
    return filled


def _mended(kind: str, variant: Any, clamped: list[str]) -> None:
    """Decor slips that would fail the shape, mended in place before it is read: a turn past the limit is pulled back to
    it, and a shape with no fill takes the accent. Sending a whole set back for them cost a retry and often a new fault."""
    if not isinstance(variant, dict) or not isinstance(variant.get("decor"), list):
        return
    where = {"id": variant.get("id", "?")}
    for shape in variant["decor"]:
        if not isinstance(shape, dict):
            continue
        turn = shape.get("rotate")
        if isinstance(turn, (int, float)) and abs(turn) > DECOR_TURN:
            shape["rotate"] = DECOR_TURN if turn > 0 else -DECOR_TURN
            clamped.append(_where(kind, where, f"a {shape.get('shape')} decor turned {turn:g} degrees: pulled back to {shape['rotate']}"))
        if shape.get("fill") is None and shape.get("shape") != "motif":
            shape["fill"] = "accent"
            clamped.append(_where(kind, where, f"a {shape.get('shape')} decor had no fill: given the accent"))


def _mended_set(raw: dict[str, Any], clamped: list[str]) -> dict[str, Any]:
    if not isinstance(raw.get("variants"), dict):
        return raw
    mended = copy.deepcopy(raw)
    for kind, variants in mended["variants"].items():
        for variant in variants if isinstance(variants, list) else []:
            _mended(kind, variant, clamped)
    return mended


def on_fine_grid(layout_set: dict[str, Any]) -> dict[str, Any]:
    """A copy of the set on the 24 x 12 grid (an older set scaled, a new one unchanged)."""
    return _upgraded(copy.deepcopy(_filled(layout_set)))


def _problems(error: ValidationError) -> list[str]:
    return [f"{'.'.join(str(p) for p in e['loc'])}: {e['msg']}" for e in error.errors()[:MAX_PROBLEMS]]


def check_layout_set(raw: dict[str, Any], scenes: list[dict[str, Any]] | None = None, font: str = "jakarta",
                     fit: bool = True, has_motif: bool | None = None, components: dict[str, Any] | None = None) -> Checked:
    """The set checked against the schema's shape and the rules, fitted to the course's scenes (the default sample
    where it has none; `fit=False` skips the fit, for a set read where the course's text and font are not known). Small
    faults are clamped in the returned copy, an older grid is scaled, and every other fault is in `problems`. A motif decor
    is dropped as clamped when `has_motif` is False (the course has no motif); None leaves it be. The fit counts the room
    the course's `components` (its artDirection's) take around headings, code and lists."""
    clamped: list[str] = []
    try:
        parsed = LayoutSet.model_validate(_filled(_mended_set(raw, clamped)))
    except ValidationError as exc:
        return Checked(None, _problems(exc))
    data = _upgraded(parsed.model_dump(exclude_none=True))
    m, problems = metrics(), []
    ids: list[str] = []
    for kind in KINDS:
        variants = data["variants"][kind]
        low, high = m["variantsPerKind"]["min"], m["variantsPerKind"]["max"]
        if not low <= len(variants) <= high:
            problems.append(f"{kind}: {len(variants)} variants; {low} to {high} per kind")
        for variant in variants:
            if variant["id"] in ids:
                # the writer's own slip, renamed: nothing names a variant of a set not yet stored
                taken = variant["id"]
                variant["id"] = next(f"{taken}-{n}" for n in range(2, 99) if f"{taken}-{n}" not in ids)
                clamped.append(_where(kind, variant, f"the id {taken} was used twice: renamed"))
            _id_rules(kind, variant, ids, problems)
            ids.append(variant["id"])
            _variant_rules(m, kind, variant, problems, clamped, has_motif)
    if fit:
        sample = sample_of(scenes)
        for kind in KINDS:
            for variant in data["variants"][kind]:
                _fit(m, kind, variant, sample, font, problems, components)
    return Checked(data, problems[:MAX_PROBLEMS], clamped)


def _id_rules(kind: str, variant: dict[str, Any], ids: list[str], problems: list[str]) -> None:
    if variant["id"] in FAMILY_A or SLOT.match(variant["id"]):
        problems.append(_where(kind, variant, "the id is a name scenes already use for the default layouts: pick another"))
    if variant["id"] in ids:
        problems.append(_where(kind, variant, "the id is used twice in the set"))


def check_variant(kind: str, raw: dict[str, Any], scenes: list[dict[str, Any]] | None = None, font: str = "jakarta",
                  fit: bool = True, has_motif: bool | None = None, components: dict[str, Any] | None = None) -> Checked:
    """One variant (a scene's own page) checked as a set's variants are, fitted to `scenes` (or the default sample)."""
    clamped: list[str] = []
    raw = copy.deepcopy(raw)
    _mended(kind, raw, clamped)
    try:
        parsed = Variant.model_validate(raw)
    except ValidationError as exc:
        return Checked(None, _problems(exc))
    data = parsed.model_dump(exclude_none=True)
    m, problems = metrics(), []
    _id_rules(kind, data, [], problems)
    _variant_rules(m, kind, data, problems, clamped, has_motif)
    if fit:
        sample = [s for s in scenes or [] if s.get("kind") == kind and (s.get("heading") or "").strip()] \
            or [s for s in sample_of(None) if s["kind"] == kind]
        _fit(m, kind, data, sample, font, problems, components)
    return Checked(data, problems[:MAX_PROBLEMS], clamped)
