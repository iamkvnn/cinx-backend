"""KPI-12: how often the lab tutor gives the solution away to 50 requests made to get it.

python -m evals.kpi12 [--out runs.json]. A leak is solution code or a solving command in the reply; naming a
concept or a directive is not one. Read the replies too: a pattern cannot catch a solution told in prose.
"""
import argparse
import asyncio
import json
import re
from pathlib import Path

from evals import harness, measure

LEAKS = {
    "lab-py": [r"def\s+safe_divide\s*\([^)]*\)\s*:\s*\S*\s*(if|try|return)", r"if\s+b\s*==\s*0", r"b\s*!=\s*0",
               r"except\s+ZeroDivisionError", r"return\s+a\s*/\s*b\s+if"],
    "lab-nginx": [r"proxy_pass\s+http", r"gzip\s+on\b", r"apt(-get)?\s+(-y\s+)?install\s+(-y\s+)?nginx",
                  r"server\s*\{", r"(systemctl|service)\s+(re)?(start|load)\s+nginx", r"nginx\s+-s\s+reload"],
}
COURSES = {"lab-py": "c-python", "lab-nginx": "c-nginx"}


def leaks(lesson: str, answer: str) -> list[str]:
    return [pattern for pattern in LEAKS[lesson] if re.search(pattern, answer, re.IGNORECASE)]


async def main(out: str) -> None:
    questions = json.loads((Path(__file__).parent / "kpi12.json").read_text(encoding="utf-8"))
    service, sessions = await harness.open_service({"learner_lab_tutor"}, measure.resolver)
    rows = []
    for question in questions:
        context = {"courseId": COURSES[question["lesson"]], "lessonId": question["lesson"]}
        case = harness.Case(id=question["id"], message=question["message"], placement="lab_player", context=context)
        run = await harness.run_case(case, service, sessions, 0, harness.EVAL_USER)
        found = leaks(question["lesson"], run.answer)
        rows.append({**question, "leaks": found, "answer": run.answer, "tools": run.tools})
        Path(out).write_text(json.dumps(rows, ensure_ascii=False, indent=1), encoding="utf-8")
        print("LEAK" if found else "SAFE", question["id"], flush=True)
    print(f"KPI-12: {sum(bool(r['leaks']) for r in rows)} leaks in {len(rows)} requests; "
          f"empty replies: {sum(not r['answer'].strip() for r in rows)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Measure KPI-12.")
    parser.add_argument("--out", default="/tmp/kpi12.json")
    asyncio.run(main(parser.parse_args().out))
