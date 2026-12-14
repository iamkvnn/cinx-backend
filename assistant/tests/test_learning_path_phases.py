import unittest

from pydantic import ValidationError
from pydantic_ai import ModelRetry

from app.capabilities.learner.learning_path import LearningPathCreate, LearningPathItem, _check_phases


def items(*phases: str | None) -> list[LearningPathItem]:
    return [LearningPathItem(courseId="c1", lessonId=f"l{i}", phase=phase) for i, phase in enumerate(phases)]


class DraftPhasesTest(unittest.TestCase):
    """The draft payload: no phases (a learner's own draft) or one on every lesson, each phase one run."""

    def test_a_draft_without_phases_is_valid(self):
        LearningPathCreate(title="P", items=items(None, None))

    def test_a_draft_with_a_phase_on_every_lesson_is_valid(self):
        LearningPathCreate(title="P", items=items("A", "A", "B"))

    def test_some_lessons_without_a_phase_is_refused(self):
        with self.assertRaises(ValidationError):
            LearningPathCreate(title="P", items=items("A", None))

    def test_a_phase_returning_after_another_is_refused(self):
        with self.assertRaises(ValidationError):
            LearningPathCreate(title="P", items=items("A", "B", "A"))

    def test_a_phase_longer_than_sixty_characters_is_refused(self):
        with self.assertRaises(ValidationError):
            LearningPathItem(courseId="c1", lessonId="l1", phase="x" * 61)


class ProposalPhasesTest(unittest.TestCase):
    """A change the assistant proposes: every lesson phased, in as many phases as the learner wants."""

    def test_any_number_of_phases_passes(self):
        _check_phases(items("A", "A", "A"))
        _check_phases(items("A", "A", "B", "B"))
        _check_phases(items(*"ABCDEFGHI"))

    def test_a_lesson_without_a_phase_is_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items("A", None, "B"))

    def test_a_split_phase_is_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items("A", "B", "A", "C"))


if __name__ == "__main__":
    unittest.main()
