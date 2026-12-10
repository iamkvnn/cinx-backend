"""Index the policies published before the assistant listened to user.policy.* events.

Reads the user service's public policy API and builds the same document the user.policy.published
event carries (PolicyService.flattenForRag): id "policy-<slug>", source URL "/policies/<slug>",
title, summary, then sections by orderIndex. Safe to run again: a document is replaced, never duplicated.
"""

import asyncio
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import httpx  # noqa: E402

from app.billing.projection import parse_time  # noqa: E402
from app.core.config import settings  # noqa: E402
from app.core.database import SessionLocal, engine, import_entities  # noqa: E402
from app.knowledge.service import KnowledgeService  # noqa: E402


def flatten(policy: dict) -> str:
    parts = [policy.get("title") or ""]
    if policy.get("summary"):
        parts.append(policy["summary"])
    for section in sorted(policy.get("sections") or [], key=lambda s: s.get("orderIndex") or 0):
        parts.append(f"{section.get('heading') or ''}\n{section.get('bodyMarkdown') or ''}")
    return "\n\n".join(parts)


async def main() -> int:
    import_entities()
    base = settings.USER_SERVICE_BASE_URL.rstrip("/")
    async with httpx.AsyncClient(timeout=20) as client:
        listing = (await client.get(f"{base}/api/v1/policies")).raise_for_status().json()["data"]
        details = [(await client.get(f"{base}/api/v1/policies/{p['slug']}")).raise_for_status().json()["data"]
                   for p in listing]
    for policy in details:
        async with SessionLocal() as db:
            chunks = await KnowledgeService(db).replace_document(
                document_id=f"policy-{policy['slug']}", source_type="POLICY", title=policy["title"],
                # The event's content repeats the title; replace_document prefixes it again, as on the event path.
                content=flatten(policy), source_url=f"/policies/{policy['slug']}",
                version=policy.get("versionNumber"), published_at=parse_time(policy.get("publishedAt")),
            )
            await db.commit()
        print(f"indexed {policy['slug']} v{policy.get('versionNumber')}: {chunks} chunk(s)")
    await engine.dispose()
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
