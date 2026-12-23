"""Lab draft eval against the configured model: python -m evals.lab_draft [--dry-run].

Each case asks for a proposal through write_draft (no database, no credits, no learning) and counts it as passed when
it survives app/lab_drafts/validation.py within its single retry. It also reports how many passed on the first try,
since every retry costs credits. The run exits 1 when the passed share falls below FLOOR.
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

from app.lab_drafts.service import write_draft  # noqa: E402
from app.llm.gateway import ModelTier, model_for  # noqa: E402


# (description, runtime, mode)
CASES = [
    ("Tìm hai chỉ số trong mảng có tổng bằng target", "python-3.12", "FUNCTION"),
    ("Kiểm tra một chuỗi dấu ngoặc có hợp lệ không", "java-21", "FUNCTION"),
    ("Độ sâu lớn nhất của cây nhị phân", "cpp-gcc14", "FUNCTION"),
    ("Đảo ngược danh sách liên kết đơn", "node-22-ts", "FUNCTION"),
    ("Gộp các khoảng thời gian chồng lấn", "node-22-js", "FUNCTION"),
    ("Đọc n số và in tổng các số chẵn", "python-3.12", "PROGRAM"),
    ("Đếm số từ khác nhau trong một dòng", "cpp-gcc14", "PROGRAM"),
    ("Tìm các khoá học có giá trên mức trung bình từ bảng courses", "postgres-16", "PROGRAM"),
]
# (description, kind, stack or image)
WORKSPACE_CASES = [
    ("Trang todo: thêm, xoá và đánh dấu xong một việc", "PROJECT", "web-static"),
    ("Component đếm số ký tự còn lại của ô nhập", "PROJECT", "react-vite"),
    ("Cài nginx làm reverse proxy trước ứng dụng ở cổng 3000", "ENVIRONMENT", "ubuntu-node"),
    ("Tạo người dùng và phân quyền một thư mục dùng chung", "ENVIRONMENT", "ubuntu-base"),
    ("Viết script sao lưu một thư mục thành tệp nén theo ngày", "ENVIRONMENT", "ubuntu-python"),
]
FLOOR = 0.8

_DRY = {
    "signature": {"functionName": "solve", "params": [{"name": "nums", "type": "int[]"}], "returnType": "int"},
    "statement": "## Đề bài\nTính tổng.\n### Đầu vào\nnums\n### Đầu ra\nTổng\n### Ví dụ\n[1,2] -> 3",
    "solutionCode": "class Solution:\n    def solve(self, nums):\n        return sum(nums)",
    "cases": [{"name": f"Test {i}", "input": "[1,2]", "visible": i < 3} for i in range(6)],
    "hints": ["Dùng vòng lặp.", "Cộng dồn."],
}


def dry_run_model() -> FunctionModel:
    async def respond(messages, info: AgentInfo) -> ModelResponse:
        return ModelResponse(parts=[TextPart(json.dumps(_DRY, ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="dry-run")


async def run_case(model: Model, description: str, runtime: str, mode: str) -> tuple[bool, bool, list[str]]:
    usage = RunUsage()
    payload, problems = await write_draft(description, mode, runtime, model, usage)
    return payload is not None, usage.requests == 1, problems


async def run_workspace_case(model: Model, description: str, kind: str, base: str) -> tuple[bool, bool, list[str]]:
    usage = RunUsage()
    stack, image = (base, None) if kind == "PROJECT" else (None, base)
    payload, problems = await write_draft(description, None, None, model, usage, kind=kind, stack_id=stack,
                                          image_id=image)
    return payload is not None, usage.requests == 1, problems


async def main(dry_run: bool) -> int:
    model = dry_run_model() if dry_run else model_for(ModelTier.DEFAULT)
    # the dry run's one fixed answer fits only the first case
    cases = CASES[:1] if dry_run else CASES
    results = [await run_case(model, *case) for case in cases]
    if not dry_run:
        results += [await run_workspace_case(model, *case) for case in WORKSPACE_CASES]
        cases = [*cases, *WORKSPACE_CASES]
    for (description, runtime, mode), (passed, first_try, problems) in zip(cases, results):
        print(f"{'PASS' if passed else 'FAIL'} {'first try' if first_try else 'retried  '} {runtime} {mode}: {description[:50]}")
        for problem in ([] if passed else problems[:3]):
            print(f"    {problem}")
    share = sum(r[0] for r in results) / len(results)
    print(f"passed {share:.0%} (floor {FLOOR:.0%}); first try {sum(r[0] and r[1] for r in results)}/{len(results)}")
    return 0 if share >= FLOOR else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Grade lab drafts written by the configured model.")
    parser.add_argument("--dry-run", action="store_true", help="a scripted writer in place of the model: checks the runner only")
    sys.exit(asyncio.run(main(parser.parse_args().dry_run)))
