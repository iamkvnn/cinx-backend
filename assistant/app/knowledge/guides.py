"""Reconcile the internal guide manifest. No public endpoints or documents."""
import hashlib
import json
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, TypeAdapter
from sqlalchemy import delete, select

from app.knowledge.entities import KnowledgeChunk, KnowledgeDocument
from app.knowledge.service import KnowledgeService, chunk
from app.sessions.privacy import invalidate_documents

SOURCE = "PRODUCT_GUIDE"
MANIFEST = Path(__file__).resolve().parents[2] / "seeds" / "product_guides" / "guides.json"


class Guide(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    id: str = Field(pattern=r"^[a-z0-9-]{1,80}$")
    role: Literal["learner", "instructor", "admin"]
    platform: Literal["web", "mobile", "admin"]
    title: str = Field(min_length=1, max_length=300)
    steps: str = Field(min_length=1)
    version: int = Field(ge=1)
    active: bool = True

    @property
    def key(self) -> str:
        return f"guide:{self.role}:{self.platform}:{self.id}"


def read_manifest() -> list[Guide]:
    return TypeAdapter(list[Guide]).validate_json(MANIFEST.read_bytes())


async def sync_guides(service: KnowledgeService) -> dict[str, int]:
    guides = read_manifest()
    if not guides or len({g.key for g in guides}) != len(guides):
        raise ValueError("Guide manifest must be nonempty with unique keys")
    db = service.db
    rows = (await db.scalars(select(KnowledgeDocument).where(KnowledgeDocument.source_type == SOURCE))).all()
    existing = {row.id: row for row in rows}
    counts = {"indexed": 0, "unchanged": 0, "archived": 0}
    for guide in guides:
        if (guide.role == "admin") != (guide.platform == "admin"):
            raise ValueError(f"Invalid guide audience: {guide.key}")
        old = existing.pop(guide.key, None)
        if old and (old.version or 0) > guide.version:
            raise ValueError(f"Refusing older guide: {guide.key}")
        if not guide.active:
            if old:
                # Keep the revision as a tombstone. An old seed must never republish retired steps.
                if old.namespace is not None:
                    await invalidate_documents(db, [guide.key])
                    await db.execute(delete(KnowledgeChunk).where(KnowledgeChunk.document_id == guide.key))
                    counts["archived"] += 1
                old.version, old.namespace, old.content_hash = guide.version, None, None
            continue
        if old and old.namespace is None and old.version == guide.version:
            raise ValueError(f"Increase version to reactivate {guide.key}")
        content = f"{guide.title}\n\n{guide.steps}"
        digest = hashlib.sha256(f"{service.embedder.model}\n{content}".encode()).hexdigest()
        if old and old.content_hash == digest:
            old.version = guide.version
            counts["unchanged"] += 1
            continue
        pieces = chunk(content)
        vectors = await service.embedder.embed(pieces)
        if len(vectors) != len(pieces):
            raise ValueError(f"Incomplete guide embeddings: {guide.key}")
        await service.write_embedded(document_id=guide.key, source_type=SOURCE, title=guide.title,
                                     source_url=None, namespace=guide.key.rsplit(":", 1)[0],
                                     content_hash=digest, pieces=pieces, vectors=vectors)
        document = await db.get(KnowledgeDocument, guide.key)
        document.version = guide.version
        counts["indexed"] += 1
    # An accidental omission must not silently delete published help.
    if existing:
        raise ValueError(f"Set active=false explicitly for omitted guides: {sorted(existing)}")
    return counts
