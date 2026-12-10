"""Layout-set eval against the configured model: python -m evals.lesson_layouts [--dry-run] [--verbose].

Each case is a brief: a course topic, a style and the instructor's request, with the text of its sample scenes. As the
`design_course_art` tool does, without learning or a draft, a case has CozX write the course's art direction
(`design_art_direction`), draw its motif (`draw_motif`; a motif that fails is dropped, not a failure) and design a set on
the 24 x 12 grid that follows them (`design_set`), and the check of `layout_check.py` grades the set; the palette's
contrast, which learning checks, is not graded here. A last case has `design_page` draw one scene's page. A case passes
when the art direction and the set (or the page) pass within the writers' single send-back; the run reports the pass rate,
how many passed on the first try, and the problems of the ones that did not. Every reference set of the contract's `layouts/` must
pass the check too, or the run fails. It exits 1 when the passed share falls below FLOOR. A dry run answers every brief
with the cards reference set (no model), so it proves the harness and the check, not the model.
"""

import argparse
import asyncio
import json
import os
import sys

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")

from pydantic_ai import RunUsage  # noqa: E402
from pydantic_ai.messages import ModelResponse, TextPart  # noqa: E402
from pydantic_ai.models import Model  # noqa: E402
from pydantic_ai.models.function import AgentInfo, FunctionModel  # noqa: E402

from app.lesson_drafts import style_presets  # noqa: E402
from app.lesson_drafts.art_direction import design_art_direction, draw_motif  # noqa: E402
from app.lesson_drafts.contract import contract_dir  # noqa: E402
from app.lesson_drafts.layout_check import check_layout_set  # noqa: E402
from app.lesson_drafts.layout_writer import design_page, design_set  # noqa: E402
from app.lesson_drafts.writer import lesson_model  # noqa: E402


FLOOR = 0.75


def style_of(preset: str, tone: str, font: str, corner: str, backdrop: str) -> dict:
    base = {"name": "Cinx", "logo": None}
    return style_presets.build_style(base, palette=dict(getattr(style_presets.PRESETS[preset], tone)), font=font,
                                     corner=style_presets.CORNERS[corner], backdrop=backdrop, layouts={})


SQL = [
    {"kind": "title", "heading": "Chỉ mục trong cơ sở dữ liệu", "lines": ["Dành cho người mới học SQL"]},
    {"kind": "bullets", "heading": "Khi nào nên đánh chỉ mục cho một cột",
     "lines": ["Cột xuất hiện thường xuyên trong mệnh đề WHERE", "Cột dùng để nối hai bảng", "Cột dùng để sắp xếp kết quả",
               "Không đánh chỉ mục cho bảng quá nhỏ", "Cân nhắc chi phí ghi dữ liệu"]},
    {"kind": "code", "heading": "Một truy vấn dùng chỉ mục",
     "lines": ["Điều kiện lọc nằm trên cột đã đánh chỉ mục"],
     "code": "CREATE INDEX idx_orders_user ON orders (user_id);\n\nSELECT id, total\nFROM orders\nWHERE user_id = 42\nORDER BY created_at DESC\nLIMIT 10;"},
    {"kind": "compare", "heading": "Có và không có chỉ mục", "lines": [],
     "columns": [{"title": "Có chỉ mục", "items": ["Tìm kiếm nhanh hơn nhiều", "Ghi dữ liệu chậm hơn một chút", "Tốn thêm bộ nhớ"]},
                 {"title": "Không có chỉ mục", "items": ["Quét toàn bộ bảng", "Ghi dữ liệu nhanh", "Không tốn thêm bộ nhớ"]}]},
    {"kind": "takeaway", "heading": "Ghi nhớ", "lines": ["Chỉ mục giúp đọc nhanh hơn", "Mỗi chỉ mục làm chậm việc ghi",
                                                          "Đọc EXPLAIN trước khi đánh chỉ mục"]},
]
GIT = [
    {"kind": "title", "heading": "Git rebase and merge", "lines": ["For teams that share branches"]},
    {"kind": "bullets", "heading": "What each command does to history",
     "lines": ["Merge keeps both branches and adds a merge commit", "Rebase replays your commits on top of another branch",
               "Rebase rewrites commit hashes"]},
    {"kind": "code", "heading": "Rebasing a feature branch", "lines": ["Run it before you open the pull request"],
     "code": "git switch feature/login\ngit fetch origin\ngit rebase origin/main\ngit push --force-with-lease"},
    {"kind": "compare", "heading": "Merge versus rebase", "lines": [],
     "columns": [{"title": "Merge", "items": ["Keeps the true history", "Adds merge commits"]},
                 {"title": "Rebase", "items": ["Keeps a straight history", "Rewrites commits"]}]},
    {"kind": "takeaway", "heading": "Remember", "lines": ["Never rebase a branch others use", "Prefer merge on shared branches"]},
]
# (topic, request, style, scenes)
CASES = [
    ("Cơ sở dữ liệu · Chỉ mục", "Thoáng, nhiều thẻ bo tròn, dễ đọc cho người mới", style_of("bien-xanh", "light", "jakarta", "round", "dots"), SQL),
    ("Cơ sở dữ liệu · Chỉ mục", "Phong cách tạp chí: chữ lớn, ít khung, nhiều khoảng trắng", style_of("xuong-moc", "light", "noto-serif", "sharp", "none"), SQL),
    ("Git for teams", "Bold and technical, dark pages for the title and the takeaway", style_of("tim-than", "dark", "bevietnam", "default", "grid"), GIT),
    ("Git for teams", "", style_of("da-lam", "light", "noto-sans", "default", "glow"), GIT),
]


def dry_run_model() -> FunctionModel:
    reference = json.loads((contract_dir() / "layouts" / "cards.json").read_text(encoding="utf-8"))
    for key in ("id", "grid"):
        reference.pop(key, None)
    page = {k: v for k, v in reference["variants"]["bullets"][0].items() if k != "id"}
    art = json.loads((contract_dir() / "examples" / "sheet-art.json").read_text(encoding="utf-8"))
    sheet = json.loads((contract_dir() / "layouts" / "sheet.json").read_text(encoding="utf-8"))
    for key in ("id", "grid"):
        sheet.pop(key, None)
    direction = art["artDirection"]
    idea = {**{k: direction[k] for k in ("concept", "type", "colour", "avoid")}, "motifIdea": direction["motif"]["idea"],
            "palette": art["palette"], "font": art["font"], "backdrop": art["backdrop"],
            # the spreadsheet idea's page parts (sheet-art.json carries none of its own)
            "components": {"frame": "ledger", "code": "numbered", "card": "flat", "list": "rows", "heading": "kicker"}}
    motif = {**direction["motif"], "nodes": [{"shape": shape, **attrs} for shape, attrs in direction["motif"]["nodes"]]}

    async def respond(messages, info: AgentInfo) -> ModelResponse:
        prompt = str(messages[-1].parts[-1].content) if messages else ""
        if "THE SCENE" in prompt:
            answer = page
        elif "FROM AN IDEA TO PAGES" in prompt:
            answer = idea
        elif "THE COURSE'S IDEA" in prompt:
            answer = motif
        else:
            answer = sheet if "ART DIRECTION" in prompt else reference
        return ModelResponse(parts=[TextPart(json.dumps(answer, ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="dry-run")


def reference_sets() -> list[tuple[str, list[str]]]:
    """Every reference set of the contract with the problems the check finds in it (none when it passes)."""
    out = []
    for path in sorted((contract_dir() / "layouts").glob("*.json")):
        found = check_layout_set(json.loads(path.read_text(encoding="utf-8")))
        out.append((path.stem, [*found.problems, *found.clamped]))
    return out


async def run_case(model: Model, topic: str, request: str, style: dict, scenes: list[dict]) -> tuple[bool, bool, list[str], list[str]]:
    """(passed, passed on the first try, the problems of the last answer, what was clamped): the art direction, its motif
    and the set that follows them."""
    usage = RunUsage()
    art = await design_art_direction(topic, request, style, scenes, model, usage)
    if art.draft is None:
        return False, False, art.problems, []
    motif, motif_problems = await draw_motif(art.draft.concept, art.draft.motifIdea, model, usage)
    direction = art.draft.stored(motif)
    styled = {**style, "palette": art.draft.colours(), "font": art.draft.font, "artDirection": direction}
    designed = await design_set(request, topic, styled, scenes, model, usage, art_direction=direction)
    passed = designed.layout_set is not None
    notes = [f"motif dropped: {motif_problems[0]}"] if motif is None and motif_problems else []
    return passed, passed and designed.attempts == 1 and art.attempts == 1, designed.problems, [*notes, *designed.clamped]


async def run_page_case(model: Model) -> tuple[bool, bool, list[str], list[str]]:
    """One scene's page (design_page): passed, on the first try, the problems left, what was clamped."""
    topic, _, style, scenes = CASES[0]
    scene = next(s for s in scenes if s["kind"] == "bullets")
    designed = await design_page("bullets", "Trang này cần thoáng, mỗi ý một thẻ", scene, topic, style, model, RunUsage())
    passed = designed.layout_set is not None
    return passed, passed and designed.attempts == 1, designed.problems, designed.clamped


async def main(dry_run: bool, verbose: bool) -> int:
    model = dry_run_model() if dry_run else lesson_model()
    cases = CASES[:2] if dry_run else CASES
    refs = reference_sets()
    for name, found in refs:
        print(f"{'PASS' if not found else 'FAIL'} reference set {name}")
        for problem in found[:6]:
            print(f"    {problem}")
    results = [await run_case(model, *case) for case in cases]
    results.append(await run_page_case(model))
    cases = [*cases, ("one scene's page", "design_page", None, None)]
    problem_count = 0
    for case, (passed, first, problems, clamped) in zip(cases, results):
        print(f"{'PASS' if passed else 'FAIL'} {'first try' if first else 'retried  '} {case[0][:30]}: {case[1][:50] or '(no request)'}")
        problem_count += len(problems)
        for problem in (problems if not passed or verbose else [])[:6]:
            print(f"    {problem}")
        for note in (clamped if verbose else []):
            print(f"    clamped: {note}")
    share = sum(r[0] for r in results) / len(results)
    print(f"passed {sum(r[0] for r in results)}/{len(results)} = {share:.0%} (floor {FLOOR:.0%}); first try "
          f"{sum(r[1] for r in results)}/{len(results)}; problems left {problem_count}")
    return 0 if share >= FLOOR and not any(found for _, found in refs) else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Grade layout sets designed by the configured model.")
    parser.add_argument("--dry-run", action="store_true", help="a scripted writer in place of the model")
    parser.add_argument("--verbose", action="store_true", help="print the problems and clamps of passed cases too")
    args = parser.parse_args()
    sys.exit(asyncio.run(main(args.dry_run, args.verbose)))
