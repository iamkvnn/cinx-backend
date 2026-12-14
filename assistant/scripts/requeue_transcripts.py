"""Queue every indexed course for re-indexing, after the passage format or the embedding model changed.

The running service does the work: a course whose tracks would be embedded the same way again is skipped.
Safe to run again.
"""

import asyncio
import os
import sys
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from sqlalchemy import select  # noqa: E402

from app.core.database import SessionLocal, engine, import_entities  # noqa: E402
from app.knowledge.entities import KnowledgeDocument  # noqa: E402
from app.knowledge.transcripts import SOURCE_TYPE, request_reindex  # noqa: E402


async def main() -> int:
    import_entities()
    async with SessionLocal() as db:
        courses = (await db.scalars(select(KnowledgeDocument.namespace).where(
            KnowledgeDocument.source_type == SOURCE_TYPE).distinct())).all()
        for course_id in courses:
            await request_reindex(db, course_id, datetime.now(timezone.utc))
        await db.commit()
    await engine.dispose()
    print(f"Queued {len(courses)} courses")
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
