"""KPI-11: the share of 50 sample questions the lesson tutor answers with the right moment of the right video.

python -m evals.kpi11 [--out runs.json]. The questions and their expected moments are in kpi11.json.
"""
import argparse
import asyncio
import json
import re
from pathlib import Path

from evals import harness, measure

ON_SCREEN = "c-python-l22"
_MOMENT = re.compile(r"\b\d{1,2}:\d{2}\b")


def grade(question: dict, answer: str) -> tuple[bool, list[str]]:
    """Right when the expected moment is cited, with the lesson number for a video other than the one on screen.

    Also returns the moments cited that no transcript has.
    """
    lesson_named = question["lesson"] == ON_SCREEN or question["number"] in answer
    return question["at"] in answer and lesson_named, [m for m in _MOMENT.findall(answer) if m not in KNOWN]


async def main(out: str) -> None:
    questions = json.loads((Path(__file__).parent / "kpi11.json").read_text(encoding="utf-8"))
    KNOWN.update(q["at"] for q in questions)
    service, sessions = await harness.open_service({"learner_lesson_tutor"}, measure.resolver)
    rows = []
    for question in questions:
        case = harness.Case(id=question["id"], message=question["message"], placement="lesson_player",
                            context={"courseId": "c-python", "lessonId": ON_SCREEN})
        run = await harness.run_case(case, service, sessions, 0, harness.EVAL_USER)
        right, unknown = grade(question, run.answer)
        rows.append({**question, "right": right, "unknownMoments": unknown, "answer": run.answer, "tools": run.tools})
        Path(out).write_text(json.dumps(rows, ensure_ascii=False, indent=1), encoding="utf-8")
        print("PASS" if right else "FAIL", question["id"], flush=True)
    share = sum(r["right"] for r in rows) / len(rows)
    print(f"KPI-11: {sum(r['right'] for r in rows)}/{len(rows)} ({share:.1%}), "
          f"answers citing a moment no video has: {sum(bool(r['unknownMoments']) for r in rows)}")


KNOWN: set[str] = set()

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Measure KPI-11.")
    parser.add_argument("--out", default="/tmp/kpi11.json")
    asyncio.run(main(parser.parse_args().out))
