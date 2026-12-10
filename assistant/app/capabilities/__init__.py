"""Importing this package registers every capability and action type."""

from app.capabilities.learner import (  # noqa: F401
    coach,
    lab_tutor,
    course_search,
    learning_path,
    policy_qa,
    quiz_review,
    tutor,
)
from app.capabilities.admin import (  # noqa: F401
    course_review,
    metrics,
    moderation,
    operations,
)
from app.capabilities.instructor import (  # noqa: F401
    course_author,
    grading_assist,
    insights,
    lab_draft,
    lesson_author,
    practice_items,
    qna_assist,
    subtitles,
)
from app.memory import actions as memory_actions  # noqa: F401
from app.practice import service as practice_service  # noqa: F401  registers quiz.add_question
