"""Session isolation is independent of which tools a model chooses."""
import re

from app.agent.persona import Placement
from app.agent.registry import Persona
from app.core.problem import ProblemDetailException
from app.materials.service import ensure_course_editor
from app.tools.http import LEARNING, ToolHttpError, as_problem

OBJECT_FIELDS = {
    Placement.LAB_PLAYER: "lessonId",
    Placement.INSTRUCTOR_GRADING: "submissionId",
    Placement.INSTRUCTOR_QNA: "questionId",
    Placement.INSTRUCTOR_LESSON_DRAFT: "lessonId",
    Placement.ADMIN_COURSE_REVIEW: "courseId",
    Placement.ADMIN_REPORTS: "reportId",
}


def scope_id(request):
    field = OBJECT_FIELDS.get(request.placement)
    if not field:
        return None
    value = getattr(request.context, field)
    if value and request.scopeObjectId and value != request.scopeObjectId:
        raise ProblemDetailException(409, "CONFLICT", "Page and resource scope differ")
    return value or request.scopeObjectId


async def require_access(client, user, session):
    if not session or session.user_id != user.user_id or not user.has(Persona(session.persona).permission):
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Conversation not found")
    course = session.course_id
    if not course:
        if session.placement in ("lesson_player", "lab_player", "instructor_course",
                                  "instructor_grading", "instructor_qna", "instructor_lesson_draft"):
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course scope missing")
        return
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", course):
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course not found")
    if session.persona == Persona.INSTRUCTOR.value:
        await ensure_course_editor(client, user, course)
    elif session.persona == Persona.LEARNER.value:
        try:
            allowed = await client.request(LEARNING, "GET", f"/api/v1/learning/course-progress/{course}/participation",
                                           user.token)
        except ToolHttpError as exc:
            if exc.status not in (403, 404):
                raise as_problem(exc) from exc
            allowed = False
        if allowed is not True:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course no longer accessible")
