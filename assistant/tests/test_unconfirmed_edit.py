"""Regression coverage for current-turn edit claims in the instructor companion."""
import unittest
from types import SimpleNamespace

from pydantic_ai.messages import ModelRequest, ToolReturnPart

from app.agent.answers import unconfirmed_edit
from app.agent.persona import Placement


class EditConfirmationTest(unittest.TestCase):
    def setUp(self):
        self.deps = SimpleNamespace(placement=Placement.INSTRUCTOR_LESSON_DRAFT, question="Sửa cảnh 3 giúp tôi")

    def blocked(self, answer, *parts):
        return unconfirmed_edit(self.deps, answer, [ModelRequest(parts=list(parts))])

    def test_style_writes_return_text_and_emit_a_save_event(self):
        for name in ("design_scene_page", "design_lesson_layouts", "update_course_style",
                     "design_course_art", "design_course_layouts", "revise_course_layout"):
            with self.subTest(name=name):
                result = ToolReturnPart(name, "Updated the layout.", metadata={"events": [("style_changed", {})]})
                self.assertFalse(self.blocked("Mình đã chỉnh bố cục cảnh 3.", result))

    def test_structured_writes(self):
        for name, data in (("lesson_draft_edit", {"status": "SAVED"}),
                           ("draw_scene_illustration", {"changed": True})):
            with self.subTest(name=name):
                self.assertFalse(self.blocked("I updated scene 3.", ToolReturnPart(name, data)))

    def test_no_change_read_proposal_and_failed_save_are_not_writes(self):
        for part in (
            ToolReturnPart("design_scene_page", {"changed": False}),
            ToolReturnPart("design_lesson_layouts", {"changed": False}, metadata={"events": [("style_changed", {})]}),
            ToolReturnPart("draw_scene_illustration", {"changed": False}),
            ToolReturnPart("lesson_draft_edit", {"error": "CONFLICT"}),
            ToolReturnPart("lesson_draft_read", {}, metadata={"events": [("artifact", {})]}),
            ToolReturnPart("propose_course_styles", "Choose a style."),
            ToolReturnPart("lesson_draft_start", {"started": True}),
        ):
            with self.subTest(name=part.tool_name):
                self.assertTrue(self.blocked("Mình đã sửa cảnh 3 xong.", part))

    def test_recap_does_not_require_a_new_save(self):
        for answer in ("Ở lượt trước, mình đã sửa cảnh 3.", "Cảnh 3 đã được chỉnh ở phiên bản trước.",
                       "I updated scene 3 in the previous turn.", "In the prior version, I changed scene 3."):
            with self.subTest(answer=answer):
                self.assertFalse(self.blocked(answer))

    def test_past_reference_does_not_authorize_a_new_claim(self):
        for answer in ("Lượt trước mình đã sửa cảnh 2. Mình đã sửa cảnh 3 xong.",
                       "I updated scene 2 earlier, but now I updated scene 3.",
                       "Mình đã sửa cảnh 3.", "I updated scene 3."):
            with self.subTest(answer=answer):
                self.assertTrue(self.blocked(answer))
