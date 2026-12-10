from fastapi import APIRouter, Depends, Response
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.database import get_db
from app.materials.entities import CourseMaterial
from app.materials.service import MaterialService
from app.practice.entities import PracticeJob
from app.practice.service import PracticeService
from app.practice.workflow import start_practice
from app.security.auth import RequestUser, current_user, require_permission
from app.tools.http import service_client


router = APIRouter(prefix="/api/v1/assistant/instructor", tags=["assistant-instructor"])

USE_INSTRUCTOR = "assistant.agent.use.instructor"


def _instructor(user: RequestUser = Depends(current_user)) -> RequestUser:
    require_permission(user, USE_INSTRUCTOR)
    return user


class MaterialRegistration(BaseModel):
    """A file already uploaded through learning's course presigned URL."""

    fileKey: str = Field(min_length=1, max_length=300)
    fileName: str = Field(min_length=1, max_length=200)
    contentType: str = Field(min_length=1, max_length=120)


@router.post("/courses/{course_id}/materials", status_code=201)
async def register_material(course_id: str, request: MaterialRegistration, db: AsyncSession = Depends(get_db),
                            user: RequestUser = Depends(_instructor)):
    material = await MaterialService(db, service_client).register(user, course_id, request.fileKey, request.fileName,
                                                                  request.contentType)
    return _view(material)


@router.get("/courses/{course_id}/materials")
async def list_materials(course_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    return {"items": [_view(m) for m in await MaterialService(db, service_client).list(user, course_id)]}


@router.delete("/courses/{course_id}/materials/{material_id}", status_code=204)
async def delete_material(course_id: str, material_id: str, db: AsyncSession = Depends(get_db),
                          user: RequestUser = Depends(_instructor)):
    await MaterialService(db, service_client).remove(user, course_id, material_id)
    return Response(status_code=204)


class PracticeRequest(BaseModel):
    quizLessonId: str = Field(min_length=1, max_length=64)
    count: int = Field(ge=1, le=20)
    topic: str | None = Field(default=None, max_length=300)


@router.post("/courses/{course_id}/practice-jobs", status_code=202)
async def start_practice_job(course_id: str, request: PracticeRequest, db: AsyncSession = Depends(get_db),
                             user: RequestUser = Depends(_instructor)):
    """Questions arrive one by one as pending quiz.add_question actions in the job's session."""
    job = await PracticeService(db, service_client).create(user, course_id, request.quizLessonId, request.count, request.topic)
    await start_practice(job.id)
    return _job(job)


@router.get("/courses/{course_id}/practice-jobs")
async def list_practice_jobs(course_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    return {"items": [_job(j) for j in await PracticeService(db, service_client).of_course(user, course_id)]}


@router.get("/practice-jobs/{job_id}")
async def get_practice_job(job_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(_instructor)):
    return _job(await PracticeService(db, service_client).get(user, job_id))


def _job(job: PracticeJob) -> dict:
    return {
        "id": job.id, "courseId": job.course_id, "quizLessonId": job.quiz_lesson_id, "sessionId": job.session_id,
        "topic": job.topic, "requested": job.requested, "produced": job.produced, "status": job.status,
        "error": job.error, "createdAt": job.created_at.isoformat(),
    }


def _view(material: CourseMaterial) -> dict:
    return {
        "id": material.id,
        "courseId": material.course_id,
        "fileName": material.file_name,
        "contentType": material.content_type,
        "status": material.status,
        "error": material.error,
        "units": material.units,
        "createdAt": material.created_at.isoformat(),
    }
