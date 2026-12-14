"""Practice question eval against the configured model: python -m evals.practice [--dry-run].

The instructor's materials and a course's transcripts are seeded, each quiz already holds a few questions, and a
practice job runs through PracticeService.create and produce_wave directly (no DBOS). Every question is graded: a
valid answer key, an explanation citing only marks its excerpt has, the excerpt's language, and whether it repeats a
question the quiz already had. The run exits 1 when a share falls below its floor.
"""

import argparse
import asyncio
import json
import os
import re
import sys
from dataclasses import dataclass
from datetime import datetime, timezone

os.environ.setdefault("PYDANTIC_AI_NO_BANNER", "1")

import httpx  # noqa: E402
from pydantic import ValidationError  # noqa: E402
from pydantic_ai.messages import ModelResponse, TextPart, UserPromptPart  # noqa: E402
from pydantic_ai.models import Model  # noqa: E402
from pydantic_ai.models.function import AgentInfo, FunctionModel  # noqa: E402
from sqlalchemy import select  # noqa: E402
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine  # noqa: E402

from app.actions.entities import PendingAction  # noqa: E402
from app.billing.credits import CREDIT_FEATURE  # noqa: E402
from app.billing.projection import apply_snapshot  # noqa: E402
from app.core.database import Base, import_entities  # noqa: E402
from app.knowledge.hybrid import fold  # noqa: E402
from app.knowledge.service import KnowledgeService  # noqa: E402
from app.llm.gateway import ModelTier, model_for  # noqa: E402
from app.materials.extract import Unit  # noqa: E402
from app.materials.service import pieces_of  # noqa: E402
from app.practice.duplicates import closest  # noqa: E402
from app.practice.service import PracticeQuestion, PracticeService, excerpts, produce_wave  # noqa: E402
from app.practice.service import PRACTICE_PARALLEL  # noqa: E402
from app.security.auth import RequestUser  # noqa: E402
from app.tools.http import ServiceClient  # noqa: E402
from evals import fixtures, staff_fixtures  # noqa: E402


INSTRUCTOR = RequestUser("eval-instructor", "eval-token", frozenset({"INSTRUCTOR"}),
                         frozenset({"assistant.agent.use.instructor"}), False)
# (name, course, quiz lesson, questions): every excerpt the course has, so each is written from once
CASES = [
    ("materials", staff_fixtures.DRAFT_COURSE, "dq-join", 7),
    ("transcripts", "c-python", "c-python-q2", 6),
]
# a share below its floor fails the run; so does a repeat share above the ceiling
FLOORS = {"key": 1.0, "cites": 0.8, "language": 0.9}
MAX_REPEAT_SHARE = 0.1

_MARK = re.compile(r"\[([^\[\]\n]{1,40})\]")
_LOCATOR = re.compile(r"\[((?:page|slide) \d+)\]\s*")


@dataclass
class Row:
    case: str
    source: str
    question: str = ""
    key: bool = False
    cites: bool = False
    language: bool = False
    repeat: bool = False
    flagged: bool = False
    error: str | None = None


class _SameToken:
    async def exchange(self, subject_token: str, audience: str) -> str:
        return subject_token


def language(text: str) -> str:
    """vi when some letters carry Vietnamese marks, else en: enough for the two fixture languages.

    The floor is low because a slide such as "Subquery trong WHERE và FROM" is mostly English terms.
    """
    letters = [c for c in text if c.isalpha()]
    marked = sum(fold(c) != c.lower() for c in letters)
    return "vi" if letters and marked / len(letters) >= 0.02 else "en"


def cites_excerpt(explanation: str, excerpt: str) -> bool:
    """At least one [page], [slide] or [mm:ss], and every one of them in the excerpt."""
    marks = _MARK.findall(explanation)
    return bool(marks) and all(f"[{mark.strip()}]" in excerpt for mark in marks)


def valid_key(payload: dict) -> bool:
    try:
        PracticeQuestion.model_validate(payload)
    except ValidationError:
        return False
    options = [fold(o["optionText"]).strip() for o in payload["options"]]
    return len(set(options)) == len(options)


def grade(case: str, source: str, excerpt: str, payload: dict, existing: list[str]) -> Row:
    explanation = payload.get("explanation") or ""
    return Row(case, source, payload["questionText"], key=valid_key(payload), cites=cites_excerpt(explanation, excerpt),
               language=language(f"{payload['questionText']} {explanation}") == language(excerpt),
               repeat=closest(payload["questionText"], existing) is not None,
               flagged=payload.get("possibleDuplicateOf") is not None)


def dry_run_model() -> FunctionModel:
    """A plain question on the excerpt's opening words, in its language, citing its first mark: checks the runner."""

    async def respond(messages, info: AgentInfo) -> ModelResponse:
        prompt = "".join(p.content for m in messages for p in m.parts if isinstance(p, UserPromptPart))
        excerpt = prompt.split("\n\n", 1)[1].split("\n\nAlready asked:", 1)[0]
        mark = _MARK.search(excerpt)
        body = _MARK.sub("", excerpt).strip()[:80]
        vi = language(excerpt) == "vi"
        args = {"questionText": f"Đoạn này nói gì về: {body}?" if vi else f"What does this say about: {body}?",
                "questionType": "SINGLE_CHOICE",
                "options": [{"optionText": body, "isCorrect": True},
                            {"optionText": "Điều không có trong đoạn" if vi else "Something it never says", "isCorrect": False}],
                "explanation": f"{'Đoạn trích viết' if vi else 'The excerpt says'}: {body} [{mark.group(1) if mark else ''}]"}
        # structured output arrives as the JSON object itself, as text
        return ModelResponse(parts=[TextPart(json.dumps(args, ensure_ascii=False))])

    return FunctionModel(function=respond, model_name="dry-run")


async def seed(sessions: async_sessionmaker) -> None:
    """The draft course's materials cut by page and slide as the extractor cuts them, and c-python's transcripts."""
    embedder = staff_fixtures.KeywordEmbedder()
    for material in staff_fixtures.MATERIALS:
        parts = _LOCATOR.split(material["content"])
        pieces = pieces_of([Unit(locator, text.strip()) for locator, text in zip(parts[1::2], parts[2::2])])
        vectors = await embedder.embed(pieces)
        async with sessions() as db:
            await KnowledgeService(db, embedder).write_embedded(
                document_id=f"material:{material['id']}", source_type="MATERIAL", title=material["file"], source_url=None,
                namespace=staff_fixtures.DRAFT_COURSE, content_hash=None, pieces=pieces, vectors=vectors)
            await db.commit()
    await fixtures.seed_transcripts(sessions, embedder)


async def run_case(sessions: async_sessionmaker, client: ServiceClient, model: Model, case: str, course: str, quiz: str,
                   count: int) -> list[Row]:
    async with sessions() as db:
        job = await PracticeService(db, client).create(INSTRUCTOR, course, quiz, count, None)
        picked = await excerpts(db, course, None, count)
    rows: list[Row] = []
    items = [(index, source, excerpt) for index, (source, excerpt) in enumerate(picked)]
    seen: set[str] = set()
    for start in range(0, len(items), PRACTICE_PARALLEL):
        wave = items[start:start + PRACTICE_PARALLEL]
        status, error = "proposed", None
        try:
            status = await produce_wave(sessions, job.id, wave, lambda tier: model)
        except Exception as exc:  # one bad question is a row of the table, not the end of the run
            error = f"{type(exc).__name__}: {exc}"[:120]
        async with sessions() as db:
            actions = (await db.scalars(select(PendingAction).where(PendingAction.session_id == job.session_id))).all()
        new = {action.payload["source"]: action for action in actions if action.id not in seen}
        seen.update(action.id for action in actions)
        for _, source, excerpt in wave:
            if action := new.get(source[:300]):
                rows.append(grade(case, source, excerpt, action.payload, job.existing_questions or []))
            else:
                rows.append(Row(case, source, error=error or status))
        if status == "stopped":
            break
    return rows


def report(rows: list[Row]) -> int:
    def mark(ok: bool) -> str:
        return "ok" if ok else "--"

    print(f"{'case':12} {'key':4} {'cite':4} {'lang':4} {'rep':4} {'flag':4} question")
    for row in rows:
        if row.error:
            print(f"{row.case:12} {'ERROR':24} {row.source[:40]}: {row.error}")
            continue
        print(f"{row.case:12} {mark(row.key):4} {mark(row.cites):4} {mark(row.language):4} "
              f"{'yes' if row.repeat else '':4} {'yes' if row.flagged else '':4} {row.question[:80]}")
    total = len(rows)
    if not total:
        print("\nNo question was written: no excerpts?")
        return 1
    shares = {"key": sum(r.key for r in rows) / total, "cites": sum(r.cites for r in rows) / total,
              "language": sum(r.language for r in rows) / total}
    repeats = sum(r.repeat for r in rows) / total
    flagged = sum(r.repeat and r.flagged for r in rows)
    print(f"\n{total} questions: key {shares['key']:.0%}, cites {shares['cites']:.0%}, language {shares['language']:.0%}, "
          f"repeats {repeats:.0%} ({flagged} of them flagged), errors {sum(r.error is not None for r in rows)}")
    failed = [name for name, floor in FLOORS.items() if shares[name] < floor]
    failed += ["repeats"] if repeats > MAX_REPEAT_SHARE else []
    if failed:
        print("Below threshold: " + ", ".join(failed))
    return 1 if failed else 0


async def main(dry_run: bool) -> int:
    import_entities()
    engine = create_async_engine("sqlite+aiosqlite:///:memory:")
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    sessions = async_sessionmaker(engine, expire_on_commit=False)
    async with sessions() as db:
        await apply_snapshot(db, {
            "eventId": "eval-practice", "userId": INSTRUCTOR.user_id, "entitlementVersion": 1, "accessStatus": "ACTIVE",
            "features": [{"key": CREDIT_FEATURE, "type": "QUOTA", "unlimited": True}],
        }, datetime.now(timezone.utc))
        await db.commit()
    await seed(sessions)
    client = ServiceClient(_SameToken(), transport=httpx.MockTransport(staff_fixtures.handler))
    model = dry_run_model() if dry_run else model_for(ModelTier.DEFAULT)
    rows: list[Row] = []
    for case in CASES:
        rows += await run_case(sessions, client, model, *case)
    await engine.dispose()
    return report(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Grade practice questions written by the configured model.")
    parser.add_argument("--dry-run", action="store_true", help="a scripted writer in place of the model: checks the runner only")
    sys.exit(asyncio.run(main(parser.parse_args().dry_run)))
