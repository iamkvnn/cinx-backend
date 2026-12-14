"""The lesson draft and the course look the instructor_lesson_author chat suite reads and changes."""

import json
from datetime import datetime, timezone

import httpx
from sqlalchemy import delete, select

from app.lesson_drafts import style_presets as catalogue
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.schemas import Scene
from evals import staff_fixtures

COURSE, LESSON, DRAFT_ID = staff_fixtures.DRAFT_COURSE, "dl-21", "ld-eval-1"
COURSE_URL = f"/api/v1/learning/instructor/courses/{COURSE}"
SLIDES = [{"file": "slide-join-cte.pptx", "locator": "slide 3", "materialId": "m-slides"}]


def _scene(n: int, kind: str, heading: str, narration: str, lines: list[str] | None = None,
           code: str | None = None, columns: list | None = None) -> dict:
    return {"id": f"s{n}", "kind": kind, "heading": heading, "lines": lines or [], "code": code, "columns": columns,
            "narration": narration, "seconds": 20, "sources": SLIDES, "origin": "ai"}


SCENES = [
    _scene(1, "title", "Nối bảng với JOIN", "Bài này nói về JOIN. JOIN dùng để lấy dữ liệu từ nhiều bảng trong một câu truy vấn."),
    _scene(2, "bullets", "Các loại JOIN", "Có ba điều cần nhớ. INNER JOIN chỉ giữ dòng khớp. LEFT JOIN giữ mọi dòng bên trái. "
           "Nối ba bảng thì viết JOIN lần lượt.", ["INNER JOIN", "LEFT JOIN", "Nối ba bảng"]),
    _scene(3, "code", "Ví dụ INNER JOIN", "Ở đây ta nối bảng đơn hàng với bảng khách hàng theo mã khách hàng. Câu lệnh chọn tên "
           "khách và tổng tiền của từng đơn. Chỉ những đơn có khách tương ứng mới xuất hiện trong kết quả. Nếu một đơn hàng "
           "không có khách nào khớp thì nó bị loại hoàn toàn.",
           code="SELECT k.ten, d.tong_tien\nFROM don_hang d\nJOIN khach_hang k ON k.id = d.khach_id;"),
    _scene(4, "compare", "INNER JOIN và LEFT JOIN", "Hai phép nối khác nhau ở dòng không khớp. INNER JOIN bỏ dòng đó, còn LEFT JOIN "
           "giữ lại và để trống cột bên phải.", columns=[{"title": "INNER JOIN", "items": ["Chỉ dòng khớp"]},
                                                        {"title": "LEFT JOIN", "items": ["Giữ mọi dòng bên trái"]}]),
    _scene(5, "bullets", "Lỗi hay gặp", "Nối sai khoá làm số dòng nhân lên. Hãy kiểm tra số dòng sau khi nối.",
           ["Nhân bản dòng khi nối sai khoá"]),
    _scene(6, "takeaway", "Ghi nhớ", "Chọn loại JOIN theo việc bạn có muốn giữ dòng không khớp hay không.",
           ["Chọn JOIN theo dòng muốn giữ"]),
]

for _scene_row in SCENES:
    Scene.model_validate(_scene_row)

DEFAULT_STYLE = {"version": 1, "family": "A", "name": "SQL thực chiến", "logo": None,
                 "palette": catalogue.derive_palette("#0F766E", "#F59E0B", "light"), "font": "jakarta", "corner": 1,
                 "backdrop": "dots", "layouts": {"title": "split", "bullets": "list", "code": "wide",
                                                 "compare": "columns", "takeaway": "card"}, "template": None,
                 "artDirection": {"concept": "Bảng dữ liệu", "components": {}}}
state = {"style": DEFAULT_STYLE, "version": 1}
# the eval's instructor, set by the harness
OWNER = ""


def _ok(data) -> httpx.Response:
    return httpx.Response(200, json={"success": True, "message": "", "data": data})


def handler(request: httpx.Request) -> httpx.Response:
    path = request.url.path
    body = json.loads(request.content) if request.content else None
    if path == COURSE_URL:
        return _ok({"id": COURSE, "ownerId": OWNER, "myRole": "OWNER"})
    if path == "/api/v1/learning/instructor/brand-kit":
        return _ok({"displayName": "CinX", "templates": [], "assets": {}})
    if path == "/api/v1/learning/instructor/lesson-styles/check":
        return _ok(body["spec"])
    if path == f"{COURSE_URL}/lesson-style":
        if request.method == "PUT":
            state["style"], state["version"] = body["spec"], state["version"] + 1
        return _ok({"style": state["style"], "version": state["version"], "source": "COZX", "templateId": None,
                    "outdatedLessons": [], "assets": {}})
    return staff_fixtures.handler(request)


async def reset(sessions) -> None:
    """Every case starts from the same draft and look."""
    state.update(style=DEFAULT_STYLE, version=1)
    stamp = datetime.now(timezone.utc)
    async with sessions() as db:
        await db.execute(delete(LessonDraft).where(LessonDraft.id == DRAFT_ID))
        db.add(LessonDraft(id=DRAFT_ID, course_id=COURSE, lesson_id=LESSON, lesson_type="VIDEO",
                           created_by=OWNER, owner_id=OWNER, brief="Nối bảng", language="vi",
                           target_minutes=3, status="OPEN", scenes=[dict(s) for s in SCENES], version=1, credits=0,
                           created_at=stamp, updated_at=stamp))
        await db.commit()


CONTENT = ("kind", "heading", "lines", "code", "columns", "narration")


async def draft_limits(expect: dict, sessions) -> list[str]:
    """What the draft has to look like after the turn: {count, gone, order, only, shorter, contains}."""
    async with sessions() as db:
        scenes = (await db.scalar(select(LessonDraft).where(LessonDraft.id == DRAFT_ID))).scenes
    now = {s["id"]: s for s in scenes}
    reasons = []
    if "count" in expect and len(scenes) != expect["count"]:
        reasons.append(f"{len(scenes)} scenes instead of {expect['count']}")
    reasons += [f"{sid} still there" for sid in expect.get("gone", []) if sid in now]
    if "order" in expect and [s["id"] for s in scenes] != expect["order"]:
        reasons.append(f"order {[s['id'] for s in scenes]}")
    if "only" in expect:
        # "only": the scenes that may differ; every other one stays word for word
        for before in SCENES:
            sid = before["id"]
            if sid in expect["only"] or sid in expect.get("gone", []):
                continue
            if sid not in now or any(now[sid].get(k) != before.get(k) for k in CONTENT):
                reasons.append(f"{sid} changed unasked")
    for sid in expect.get("changed", []):
        before = next(s for s in SCENES if s["id"] == sid)
        if sid not in now or all(now[sid].get(k) == before.get(k) for k in CONTENT):
            reasons.append(f"{sid} not changed")
    for sid in expect.get("shorter", []):
        before = next(s for s in SCENES if s["id"] == sid)
        words = len(now.get(sid, {}).get("narration", "").split())
        if not 0 < words <= 0.75 * len(before["narration"].split()):
            reasons.append(f"{sid} narration has {words} words, not shorter")
    for sid, text in expect.get("contains", {}).items():
        if text.casefold() not in json.dumps(now.get(sid, {}), ensure_ascii=False).casefold():
            reasons.append(f"{sid} lacks {text!r}")
    return reasons
