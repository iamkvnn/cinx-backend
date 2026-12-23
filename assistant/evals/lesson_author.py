"""Lesson draft eval against the configured model: python -m evals.lesson_author [--dry-run] [--verbose].

Each case writes a first draft as the job does for a draft started from an approved outline (no database, no credits):
the case gives a fixed outline (title to takeaway), then each scene is written in turn (`write_scene`) with the page
variants of family A to pick a slot from, and a scene the model marks gets a drawing while the lesson's allowance lasts
(`illustrated`). A case passes when every call succeeds within its single retry and, when the case gives passages, at
least half of the scenes cite them; a dry run also needs the scripted drawing to pass its check. The run also reports alignment, the share of cued on-screen lines whose
own sentences speak them, two ways: lexical (`alignment.aligned`, the writer's own cheap check, which misses
paraphrases) and judged (the model reads each line with its sentences and says whether they speak it). It exits 1 when
the passed share falls below FLOOR or judged alignment below ALIGN_FLOOR.
"""

import argparse
import asyncio
import json
import os
import sys

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")

from pydantic import BaseModel  # noqa: E402
from pydantic_ai import Agent, NativeOutput, RunUsage  # noqa: E402
from pydantic_ai.messages import ModelResponse, TextPart  # noqa: E402
from pydantic_ai.models import Model  # noqa: E402
from pydantic_ai.models.function import AgentInfo, FunctionModel  # noqa: E402

from app.lesson_drafts.alignment import aligned, in_order, missed, sentence_span  # noqa: E402
from app.lesson_drafts.illustrations import allowed_for  # noqa: E402
from app.lesson_drafts.layouts import applicable  # noqa: E402
from app.llm.gateway import writer_settings  # noqa: E402
from app.lesson_drafts.schemas import Scene  # noqa: E402
from app.lesson_drafts.sentences import split_sentences  # noqa: E402
from app.core.config import settings  # noqa: E402
from app.lesson_drafts.service import illustrated  # noqa: E402
from app.lesson_drafts.writer import Passage, lesson_model, write_scene  # noqa: E402


INDEX = [
    Passage("P1", "m1", "Giáo trình CSDL.pdf", "[p.118] Quy tắc tiền tố trái nhất: chỉ mục (a, b) phục vụ điều kiện "
                                               "trên a, hoặc a và b, không phục vụ riêng b."),
    Passage("P2", "m1", "Giáo trình CSDL.pdf", "[p.121] Biểu thức trên cột được đánh chỉ mục làm mất khả năng tìm "
                                               "kiếm theo chỉ mục (non-sargable)."),
    Passage("P4", "m1", "Giáo trình CSDL.pdf", "[p.130] EXPLAIN cho thấy kế hoạch thực thi: Seq Scan đọc cả bảng, "
                                               "Index Scan đi qua chỉ mục; EXPLAIN ANALYZE chạy thật và đo thời gian."),
    Passage("P3", "m2", "Chương 5.pptx", "[slide 7] LIKE '%abc' không dùng được chỉ mục B-Tree; dùng chỉ mục toàn văn."),
]
SQL_OUTLINE = [("title", "Lỗi đánh chỉ mục", 10), ("bullets", "Thứ tự cột trong chỉ mục", 30),
               ("code", "Một truy vấn dùng chỉ mục", 30), ("compare", "Có và không có chỉ mục", 30),
               ("bullets", "Khi nào nên đánh chỉ mục", 30), ("takeaway", "Ghi nhớ", 20)]
EXPLAIN_OUTLINE = [("title", "Đọc kế hoạch thực thi", 10), ("bullets", "EXPLAIN cho biết gì", 30),
                   ("code", "Một câu EXPLAIN", 30), ("takeaway", "Ghi nhớ", 20)]
PYTHON_OUTLINE = [("title", "Vòng lặp for", 10), ("bullets", "for và range", 30), ("code", "Đếm từ 1 đến 5", 30),
                  ("takeaway", "Ghi nhớ", 20)]
GIT_OUTLINE = [("title", "Rebase versus merge", 10), ("compare", "Merge and rebase", 30),
               ("code", "Rebasing a branch", 30), ("takeaway", "Remember", 20)]
# (brief, language, lesson type, passages, outline of (kind, title, seconds))
CASES = [
    ("Chỉ mục · Những lỗi thường gặp khi đánh chỉ mục", "vi", "VIDEO", INDEX, SQL_OUTLINE),
    ("Chỉ mục · Đọc kế hoạch thực thi EXPLAIN", "vi", "ARTICLE", INDEX, EXPLAIN_OUTLINE),
    ("Python cơ bản · Vòng lặp for và range", "vi", "VIDEO", [], PYTHON_OUTLINE),
    ("Git · Rebase versus merge", "en", "VIDEO", [], GIT_OUTLINE),
]
FLOOR = 0.75
ALIGN_FLOOR = 0.9
_SAY = "Bài này đi qua những lỗi thường gặp khi đánh chỉ mục."
_DRY_DRAWING = {"idea": "ba bước: lọc, sắp xếp, lấy kết quả", "aspect": 2.4, "nodes": [
    {"shape": "rect", "x": 4, "y": 30, "width": 26, "height": 40, "rx": 6, "fill": "soft", "stroke": "brand", "strokeWidth": 1.5},
    {"shape": "line", "x1": 32, "y1": 50, "x2": 40, "y2": 50, "stroke": "muted", "strokeWidth": 2, "round": True},
    {"shape": "rect", "x": 42, "y": 30, "width": 26, "height": 40, "rx": 6, "fill": "brand"},
    {"shape": "polyline", "points": "72,50 84,50 96,50", "stroke": "accent", "strokeWidth": 2, "round": True}]}
_DRY_PARTS = {
    "title": {"subtitle": "Chương 2", "intro": _SAY, "citations": []},
    "bullets": {"points": [{"line": "Cột lọc đứng đầu", "say": "Cột bạn luôn lọc phải đứng đầu chỉ mục."},
                           {"line": "Tránh hàm trên cột", "say": "Tránh bọc cột trong một hàm."}],
                "citations": [{"ref": "P1", "quote": "Quy tắc tiền tố trái nhất"}], "slot": 2,
                "illustrate": "các bước lọc rồi sắp xếp", "label": "Bước 1"},
    "takeaway": {"points": [{"line": "Đọc EXPLAIN", "say": "Hãy đọc EXPLAIN trước."}],
                 "citations": [{"ref": "P2", "quote": "non-sargable"}]},
    "code": {"notice": {"line": "Chú ý WHERE", "say": "Chú ý mệnh đề WHERE."}, "code": "SELECT *\nFROM t\nWHERE a = 1;",
             "walk": [{"to_line": 3, "say": "Ta lọc bảng t theo cột a."}],
             "focus": [{"line": 3, "text": "a = 1", "label": "điều kiện", "say": "Điều kiện a bằng 1."}],
             "citations": [{"ref": "P2", "quote": "non-sargable"}]},
    "compare": {"columns": [{"title": "Có chỉ mục", "items": ["tìm nhanh"], "say": "Có chỉ mục thì tìm nhanh."},
                            {"title": "Không chỉ mục", "items": ["quét cả bảng"], "say": "Không chỉ mục phải quét cả bảng."}],
                "citations": []},
}


def dry_run_model() -> FunctionModel:
    async def respond(messages, info: AgentInfo) -> ModelResponse:
        prompt = str(messages[-1].parts[-1].content) if messages else ""
        kind = next((k for k in _DRY_PARTS if f"kind {k}," in prompt), None)
        answer = _DRY_DRAWING if "ILLUSTRATION RULES" in prompt else _DRY_PARTS[kind]
        return ModelResponse(parts=[TextPart(json.dumps(answer, ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="dry-run")


class Verdicts(BaseModel):
    says: list[bool]


JUDGE = Agent(
    output_type=NativeOutput(Verdicts), name="lesson-alignment-judge", retries=1,
    instructions=("You check a narrated lesson. For each numbered pair, answer true when the spoken words talk about the "
                  "on-screen line (the same idea; other words are fine), false when they talk about something else. "
                  "One answer per pair, in order."))


async def judged(scenes: list[Scene], model: Model, usage: RunUsage) -> tuple[int, int, list[str]]:
    """(lines the judge says are spoken by their own sentences, cued lines, the misses), one call per scene."""
    matched = total = 0
    out: list[str] = []
    for scene in scenes:
        stored = scene.model_dump()
        cues, sentences = stored.get("cues") or [], split_sentences(stored["narration"])
        if scene.kind == "title" or not cues:
            continue
        pairs = [(line, " ".join(sentences[i] for i in sentence_span(cues, at, len(sentences))))
                 for at, line in enumerate(stored["lines"]) if cues[at] is not None]
        prompt = "\n\n".join(f"{n}. Line: {line}\n   Spoken: {spoken}" for n, (line, spoken) in enumerate(pairs, 1))
        result = await JUDGE.run(prompt, model=model, usage=usage,
                                 model_settings=writer_settings(model, 4000, 120, settings.LESSON_DRAFT_REASONING_EFFORT))
        says = result.output.says
        if len(says) != len(pairs):
            # an answer that does not fit is no verdict: those lines count as missed, never as passed
            says = [False] * len(pairs)
        total += len(pairs)
        matched += sum(says)
        out += [f"[{scene.kind}] {line!r} on {spoken!r}" for (line, spoken), ok in zip(pairs, says) if not ok]
    return matched, total, out


def misses(scenes: list[Scene]) -> list[str]:
    """Each cued line the metric counts as missed, with the sentence it comes in on: what --verbose prints."""
    out = []
    for scene in scenes:
        stored = scene.model_dump()
        sentences = split_sentences(stored["narration"])
        for at in missed(stored):
            out.append(f"[{scene.kind}] {stored['lines'][at]!r} on {sentences[stored['cues'][at]]!r}")
    return out


def alignment(scenes: list[Scene]) -> tuple[int, int]:
    """(aligned lines, cued lines) over a script; a scene whose lines come in out of order counts none as aligned."""
    matched = total = 0
    for scene in scenes:
        stored = scene.model_dump()
        got, cued = aligned(stored)
        matched += got if in_order(stored) else 0
        total += cued
    return matched, total


async def drafted(model: Model, brief: str, language: str, lesson_type: str, passages: list[Passage],
                  planned: list[tuple[str, str, int]], usage: RunUsage) -> tuple[list[Scene] | None, list[str], int, int]:
    """The draft as `produce_first_draft` writes one from an approved outline, scene by scene, with the page variants of
    family A and a drawing for a scene the model marks. Also returns how many calls a first try takes (one per scene) and
    how many illustrations were drawn."""
    outline = [{"id": f"s{i + 1}", "kind": kind, "heading": title, "seconds": seconds}
               for i, (kind, title, seconds) in enumerate(planned)]
    options = applicable(None, None)
    left = allowed_for(len(outline))
    drawn = 0
    scenes: list[Scene] = []
    for index in range(len(outline)):
        previous = scenes[-1].narration if scenes else ""
        scene, problems, idea = await write_scene(brief, language, lesson_type, outline, index, previous, passages, model,
                                                  usage, 120, options[outline[index]["kind"]], max(left, 0))
        if scene is None:
            return None, [f"scene {index + 1}: {p}" for p in problems], len(outline), drawn
        stored = scene.model_dump()
        drawing = await illustrated(idea, stored, model, usage) if idea and left > 0 else None
        if drawing:
            stored["illustration"], left, drawn = drawing, left - 1, drawn + 1
        outline[index] = {**outline[index], **stored}
        scenes.append(Scene.model_validate(stored))
    return scenes, [], len(outline), drawn


async def run_case(model: Model, brief: str, language: str, lesson_type: str, passages: list[Passage],
                   planned: list[tuple[str, str, int]], judge: bool, dry_run: bool) -> tuple[bool, bool, list[str], tuple[int, int], list[str],
                                                                                       tuple[int, int] | None, int]:
    usage = RunUsage()
    scenes, problems, calls, drawn = await drafted(model, brief, language, lesson_type, passages, planned, usage)
    if scenes is None:
        return False, False, problems, (0, 0), [], None, 0
    if passages and sum(1 for s in scenes if s.sources) * 2 < len(scenes):
        problems = [f"only {sum(1 for s in scenes if s.sources)} of {len(scenes)} scenes cite the passages"]
    if dry_run and not drawn:
        problems = [*problems, "the scripted illustration was not drawn or did not pass its check"]
    # a drawing adds calls to the first try: one send-back-free request each
    first_try = usage.requests == calls + drawn
    verdict = None
    lexical_misses = misses(scenes)
    if judge:
        matched, cued, judged_misses = await judged(scenes, model, RunUsage())
        verdict, lexical_misses = (matched, cued), judged_misses
    return not problems, first_try, problems, alignment(scenes), lexical_misses, verdict, drawn


async def main(dry_run: bool, verbose: bool) -> int:
    model = dry_run_model() if dry_run else lesson_model()
    cases = CASES[:1] if dry_run else CASES
    # the dry run has no model to judge with: its lexical figure stands in
    results = [await run_case(model, *case, judge=not dry_run, dry_run=dry_run) for case in cases]
    for case, (passed, first_try, problems, (matched, cued), missed_lines, verdict, drawn) in zip(cases, results):
        judged_text = f" judged {verdict[0]}/{verdict[1]}" if verdict else ""
        print(f"{'PASS' if passed else 'FAIL'} {'first try' if first_try else 'retried  '} lexical {matched}/{cued}"
              f"{judged_text} illustrations {drawn} {case[2]} {case[1]}: {case[0][:50]}")
        for problem in ([] if passed else problems[:3]):
            print(f"    {problem}")
        for line in (missed_lines if verbose else []):
            print(f"    missed {line}")
    share = sum(r[0] for r in results) / len(results)
    lexical = sum(r[3][0] for r in results), sum(r[3][1] for r in results)
    graded = [r[5] for r in results if r[5]]
    judged_total = (sum(v[0] for v in graded), sum(v[1] for v in graded)) if graded else lexical
    align = judged_total[0] / judged_total[1] if judged_total[1] else 0.0
    print(f"passed {share:.0%} (floor {FLOOR:.0%}); first try {sum(r[0] and r[1] for r in results)}/{len(results)}; "
          f"lexical {lexical[0]}/{lexical[1]}; {'judged' if graded else 'lexical'} {judged_total[0]}/{judged_total[1]} "
          f"= {align:.0%} (floor {ALIGN_FLOOR:.0%})")
    return 0 if share >= FLOOR and align >= ALIGN_FLOOR else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Grade first lesson drafts written by the configured model.")
    parser.add_argument("--dry-run", action="store_true", help="a scripted writer in place of the model")
    parser.add_argument("--verbose", action="store_true", help="print each line the alignment judge (or, in a dry run, the lexical check) misses")
    args = parser.parse_args()
    sys.exit(asyncio.run(main(args.dry_run, args.verbose)))
