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
    """What the assistant proposes: every lesson phased, 3 to 8 phases, fewer only for a shorter path."""

    def test_three_to_eight_phases_pass(self):
        _check_phases(items("A", "B", "C"))
        _check_phases(items(*"ABCDEFGH"))

    def test_two_phases_on_a_long_path_are_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items("A", "A", "B", "B"))

    def test_nine_phases_are_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items(*"ABCDEFGHI"))

    def test_a_short_path_may_have_fewer_phases(self):
        _check_phases(items("A", "B"))

    def test_a_lesson_without_a_phase_is_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items("A", None, "B"))

    def test_a_split_phase_is_sent_back(self):
        with self.assertRaises(ModelRetry):
            _check_phases(items("A", "B", "A", "C"))


if __name__ == "__main__":
    unittest.main()
