"""An answer that ran out of output tokens says so, and a small window keeps room for its input."""

import unittest

from app.llm.budget import capped
from tests.test_chat import ChatTestBase


class CutAnswerTest(ChatTestBase):
    async def test_a_cut_answer_is_marked(self):
        from unittest.mock import patch

        from app.agent import runtime

        original = runtime.context_tokens

        def cut(messages):
            messages[-1].finish_reason = "length"
            return original(messages)

        with patch("app.agent.runtime.context_tokens", cut):
            _, events = await self.turn(self.service(["Bắt đầu câu trả lời"]), message="kể chuyện")
        self.assertIn("viết tiếp", events[-1]["data"]["answer"])


class CappedTest(unittest.TestCase):
    def test_output_is_at_most_a_quarter_of_the_window(self):
        self.assertEqual(capped({"max_tokens": 16384}, 32768)["max_tokens"], 8192)
        self.assertEqual(capped({"max_tokens": 16384, "temperature": 0.2}, 256000), {"max_tokens": 16384, "temperature": 0.2})


if __name__ == "__main__":
    unittest.main()
