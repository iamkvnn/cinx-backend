"""Importing this package registers every suggestion kind, as importing app.capabilities registers capabilities."""

from app.suggestions.catalog import course_check  # noqa: F401
from app.suggestions.catalog import qna_draft  # noqa: F401
from app.suggestions.catalog import grading  # noqa: F401
