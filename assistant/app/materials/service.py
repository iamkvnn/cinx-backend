"""Course materials: registered by an instructor who may edit the course, read from learning, indexed by page."""

# MaterialService.list would shadow the built-in in its own annotations on Python 3.12
from __future__ import annotations

import logging
import uuid
from collections.abc import Awaitable, Callable
from datetime import datetime, timezone

import httpx
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.core.http_clients import internal_get as _internal_get
from app.core.config import settings
from app.core.problem import ProblemDetailException
from app.knowledge.embedder import Embedder
from app.knowledge.service import KnowledgeService, chunk
from app.materials.entities import CourseMaterial
from app.materials.extract import UnsupportedMaterial, extract, kind_of
from app.security.auth import RequestUser
from app.security.service_token import service_access_token
from app.sessions.privacy import invalidate_context
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


logger = logging.getLogger(__name__)
SOURCE_TYPE = "MATERIAL"
MAX_PER_COURSE = 30
MAX_ATTEMPTS = 3

# file key -> bytes; swapped for a fake in tests
FetchMaterial = Callable[[str], Awaitable[bytes]]


class MaterialFetchError(Exception):
    """Learning could not hand over the file now; extraction is tried again later."""


def now() -> datetime:
    return datetime.now(timezone.utc)


def document_id(material_id: str) -> str:
    return f"material:{material_id}"


async def ensure_course_editor(client: ServiceClient, user: RequestUser, course_id: str) -> None:
    """Learning answers 404 unless the caller is an editor, manager or owner of the course."""
    try:
        await client.request(LEARNING, "GET", f"/api/v1/learning/instructor/courses/{course_id}", user.token)
    except ToolHttpError as exc:
        if exc.status in (403, 404):
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course not found") from exc
        raise ProblemDetailException(503, "UPSTREAM_UNAVAILABLE", "Learning is unreachable", retryable=True) from exc


async def fetch_from_learning(file_key: str, transport: httpx.AsyncBaseTransport | None = None) -> bytes:
    token = await service_access_token("cinx-learning-internal")
    try:
        response = await _internal_get(settings.LEARNING_SERVICE_BASE_URL, token, "/internal/courses/materials/content",
                                       params={"key": file_key}, accept=None, transport=transport,
                                       timeout=settings.LEARNING_INTERNAL_TIMEOUT_SECONDS)
    except httpx.HTTPError as exc:
        raise MaterialFetchError("learning is unreachable") from exc
    if response.status_code in (400, 404):
        raise UnsupportedMaterial("The file is not available" if response.status_code == 404 else "The file is not a course upload")
    if response.status_code >= 400:
        raise MaterialFetchError(f"learning answered {response.status_code}")
    return response.content


class MaterialService:
    def __init__(self, db: AsyncSession, client: ServiceClient):
        self.db = db
        self.client = client

    async def register(self, user: RequestUser, course_id: str, file_key: str, file_name: str, content_type: str) -> CourseMaterial:
        await ensure_course_editor(self.client, user, course_id)
        try:
            kind = kind_of(content_type, file_name)
        except UnsupportedMaterial as exc:
            raise ProblemDetailException(400, "MATERIAL_UNSUPPORTED", str(exc)) from exc
        if not file_key.startswith("courses/"):
            raise ProblemDetailException(400, "VALIDATION_FAILED", "Upload the file through the course upload first")
        if len(await self._of_course(course_id)) >= MAX_PER_COURSE:
            raise ProblemDetailException(409, "MATERIAL_LIMIT_REACHED", f"At most {MAX_PER_COURSE} materials per course")
        stamp = now()
        material = CourseMaterial(id=str(uuid.uuid4()), course_id=course_id, uploaded_by=user.user_id, file_key=file_key,
                                  file_name=file_name[:200], content_type=kind, status="PENDING", units=0, attempts=0,
                                  created_at=stamp, updated_at=stamp)
        self.db.add(material)
        await self.db.commit()
        return material

    async def list(self, user: RequestUser, course_id: str) -> list[CourseMaterial]:
        await ensure_course_editor(self.client, user, course_id)
        return await self._of_course(course_id)

    async def remove(self, user: RequestUser, course_id: str, material_id: str) -> None:
        """Drops the material and its index; the file itself stays in learning's storage."""
        await ensure_course_editor(self.client, user, course_id)
        material = await self.db.get(CourseMaterial, material_id)
        if material is None or material.course_id != course_id:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Material not found")
        await KnowledgeService(self.db).drop_documents([document_id(material_id)])
        await invalidate_context(self.db, course=course_id)
        await self.db.delete(material)
        await self.db.commit()

    async def _of_course(self, course_id: str) -> list[CourseMaterial]:
        rows = await self.db.scalars(
            select(CourseMaterial).where(CourseMaterial.course_id == course_id).order_by(CourseMaterial.created_at.desc()))
        return list(rows.all())


def pieces_of(units) -> list[str]:
    """Each unit chunked on its own, every chunk opened by its page or slide, so citations stay exact."""
    return [f"[{unit.locator}] {piece}" for unit in units for piece in chunk(unit.text)]


async def extract_pending(sessions: async_sessionmaker[AsyncSession], embedder: Embedder | None = None,
                          fetch: FetchMaterial = fetch_from_learning, limit: int = 3) -> int:
    """Read, extract and index waiting materials; a transient failure is retried, a bad file marked FAILED."""
    embedder = embedder or Embedder()
    async with sessions() as db:
        pending = list((await db.scalars(select(CourseMaterial).where(CourseMaterial.status == "PENDING")
                                          .order_by(CourseMaterial.created_at).limit(limit))).all())
    done = 0
    for material in pending:
        try:
            units = extract(await fetch(material.file_key), material.content_type, material.file_name)
            if not units:
                raise UnsupportedMaterial("No text found; a scanned file needs text recognition first")
            pieces = pieces_of(units)
            vectors = await embedder.embed(pieces)
            async with sessions() as db:
                await KnowledgeService(db, embedder).write_embedded(
                    document_id=document_id(material.id), source_type=SOURCE_TYPE, title=material.file_name,
                    source_url=None, namespace=material.course_id, content_hash=None, pieces=pieces, vectors=vectors)
                row = await db.get(CourseMaterial, material.id)
                if row is None:
                    # deleted while it was being read: drop what was just written
                    await KnowledgeService(db, embedder).drop_documents([document_id(material.id)])
                else:
                    row.status, row.units, row.error, row.updated_at = "READY", len(units), None, now()
                await db.commit()
            done += 1
        except UnsupportedMaterial as exc:
            await _mark(sessions, material.id, failed=str(exc))
        except Exception:
            logger.exception("Material extraction failed material=%s", material.id)
            await _mark(sessions, material.id, failed=None)
    return done


async def _mark(sessions: async_sessionmaker[AsyncSession], material_id: str, failed: str | None) -> None:
    async with sessions() as db:
        row = await db.get(CourseMaterial, material_id)
        if row is None:
            return
        row.attempts += 1
        if failed is not None or row.attempts >= MAX_ATTEMPTS:
            row.status, row.error = "FAILED", failed or "The file could not be read now; upload it again later"
        row.updated_at = now()
        await db.commit()
