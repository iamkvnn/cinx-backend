from fastapi import APIRouter, Depends, Path, Query, Response
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.instructor import USE_INSTRUCTOR
from app.core.database import get_db
from app.core.problem import ProblemDetailException
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.schemas import DraftPatch
from app.lesson_drafts.service import LessonDraftService, revision_view, summary_view, view
from app.security.auth import RequestUser, current_user, require_permission
from app.security.service_auth import ServiceCaller, service_caller
from app.tools.http import service_client


# the draft list of a course sits beside the drafts, so the prefix stops at /instructor
router = APIRouter(prefix="/api/v1/assistant/instructor", tags=["assistant-lesson-drafts"])
# not routed by the gateway: learning snapshots a draft when an author exports it
internal_router = APIRouter(prefix="/internal/lesson-drafts", tags=["assistant-internal"])
draft_reader = service_caller(frozenset({"cinx-learning-service"}), "assistant.internal.lesson-draft.read")


def _instructor(user: RequestUser = Depends(current_user)) -> RequestUser:
    require_permission(user, USE_INSTRUCTOR)
    return user


@router.get("/lesson-drafts")
async def lesson_draft_of_lesson(courseId: str = Query(max_length=64), lessonId: str = Query(max_length=64),
                                 db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    """The lesson's draft, or `item: null` when it has none (the entry then offers "Tạo bằng AI")."""
    draft = await LessonDraftService(db, service_client).of_lesson(user, courseId, lessonId)
    return {"item": view(draft) if draft else None}


@router.get("/lesson-drafts/{draft_id}")
async def get_lesson_draft(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                           user: RequestUser = Depends(_instructor)):
    return view(await LessonDraftService(db, service_client).get(user, draft_id))


@router.patch("/lesson-drafts/{draft_id}")
async def patch_lesson_draft(patch: DraftPatch, draft_id: str = Path(max_length=36),
                             db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    """Scene operations applied in order against `version`; 409 CONFLICT when someone saved in between."""
    draft, _ = await LessonDraftService(db, service_client).patch(user, draft_id, patch)
    return view(draft)


@router.post("/lesson-drafts/{draft_id}/retry")
async def retry_lesson_draft(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                             user: RequestUser = Depends(_instructor)):
    """Writes a FAILED first draft again from its approved outline: 409 when it did not fail, 429 without credits."""
    return view(await LessonDraftService(db, service_client).retry(user, draft_id))


@router.delete("/lesson-drafts/{draft_id}", status_code=204)
async def delete_lesson_draft(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                              user: RequestUser = Depends(_instructor)):
    await LessonDraftService(db, service_client).remove(user, draft_id)
    return Response(status_code=204)


@router.get("/courses/{course_id}/lesson-drafts")
async def lesson_drafts_of_course(course_id: str = Path(max_length=64), db: AsyncSession = Depends(get_db),
                                  user: RequestUser = Depends(_instructor)):
    """The course's drafts without their scenes, for the curriculum tree's chips; newest change first."""
    drafts = await LessonDraftService(db, service_client).of_course(user, course_id)
    return {"items": [summary_view(draft) for draft in drafts]}


@router.get("/lesson-drafts/{draft_id}/revisions")
async def lesson_draft_revisions(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                                 user: RequestUser = Depends(_instructor)):
    """The kept versions (the latest 30), newest first: who made the change that replaced each one, and when."""
    revisions = await LessonDraftService(db, service_client).revisions(user, draft_id)
    return {"items": [revision_view(revision) for revision in revisions]}


@router.get("/lesson-drafts/{draft_id}/revisions/{version}")
async def lesson_draft_revision(draft_id: str = Path(max_length=36), version: int = Path(ge=1),
                                db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    revision = await LessonDraftService(db, service_client).revision(user, draft_id, version)
    return {**revision_view(revision), "scenes": revision.scenes}


class RestoreRequest(BaseModel):
    # the version of the draft the author is looking at, so a restore never overwrites a newer change
    version: int = Field(ge=1)


@router.post("/lesson-drafts/{draft_id}/revisions/{version}/restore")
async def restore_lesson_draft_revision(request: RestoreRequest, draft_id: str = Path(max_length=36),
                                        version: int = Path(ge=1), db: AsyncSession = Depends(get_db),
                                        user: RequestUser = Depends(_instructor)):
    """Brings the revision back as a new version (the scenes it replaces are kept, so a restore can be undone)."""
    return view(await LessonDraftService(db, service_client).restore(user, draft_id, version, request.version))


@internal_router.get("/{draft_id}")
async def internal_lesson_draft(draft_id: str = Path(max_length=36), db: AsyncSession = Depends(get_db),
                                caller: ServiceCaller = Depends(draft_reader)):
    """The scenes and the lesson's own layout set (`layoutSet`, or null) as they are now, for learning to snapshot into a
    build; learning checked the author's role."""
    draft = await db.get(LessonDraft, draft_id)
    if draft is None or draft.status != "OPEN":
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Lesson draft not found")
    return view(draft)
