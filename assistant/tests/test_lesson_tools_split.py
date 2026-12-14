"""Lesson chat: the look tools and their catalogue reach the model only once it opened them."""

import unittest
from types import SimpleNamespace

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support  # noqa: F401

from pydantic_ai.messages import ModelResponse, ToolCallPart
from pydantic_ai.tools import ToolDefinition

from app.capabilities.instructor import lesson_author as author


class SplitTest(unittest.IsolatedAsyncioTestCase):
    def test_the_instructions_point_at_the_opener_instead_of_carrying_the_catalogue(self):
        self.assertIn("open_look_tools", author.lesson_author.instructions)
        self.assertLess(len(author.lesson_author.instructions), len(author.LOOK_INSTRUCTIONS))
        self.assertEqual(author.open_look_tools(None), author.LOOK_INSTRUCTIONS)

    async def test_a_look_tool_is_shown_only_after_the_opener_or_a_started_draft(self):
        tools = author.build_toolset().tools
        self.assertIsNone(tools["lesson_draft_edit"].prepare)
        definition = ToolDefinition(name="update_course_style")
        prepare = tools["update_course_style"].prepare

        async def shown(*names):
            messages = [ModelResponse(parts=[ToolCallPart(name, {})]) for name in names]
            return await prepare(SimpleNamespace(messages=messages), definition)

        self.assertIsNone(await shown("lesson_draft_read"))
        self.assertIs(await shown("lesson_draft_read", "open_look_tools"), definition)
        self.assertIs(await shown("lesson_draft_start"), definition)


if __name__ == "__main__":
    unittest.main()
