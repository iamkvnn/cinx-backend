import unittest

from pydantic_ai import ModelMessagesTypeAdapter

from app.agent.turns import returned, sent_back, succeeded

# a turn as pydantic-ai 2.54 stored it: a tool call sent back, then an answer sent back, each as a `retry-prompt` part
STORED_BY_2_54 = [
    {"kind": "request", "parts": [{"part_kind": "user-prompt", "content": "go"}]},
    {"kind": "response", "parts": [{"part_kind": "tool-call", "tool_name": "t", "args": {"x": 1}, "tool_call_id": "c1"}]},
    {"kind": "request", "parts": [{"part_kind": "retry-prompt", "content": "try x=2", "tool_name": "t", "tool_call_id": "c1"}]},
    {"kind": "response", "parts": [{"part_kind": "tool-call", "tool_name": "t", "args": {"x": 2}, "tool_call_id": "c2"}]},
    {"kind": "request", "parts": [{"part_kind": "tool-return", "content": "done", "tool_name": "t", "tool_call_id": "c2"}]},
    {"kind": "response", "parts": [{"part_kind": "text", "content": "bad"}]},
    {"kind": "request", "parts": [{"part_kind": "retry-prompt", "content": "say good", "tool_name": None, "tool_call_id": "x1"}]},
    {"kind": "response", "parts": [{"part_kind": "text", "content": "good"}]},
]


class StoredTurnsTest(unittest.TestCase):
    def test_a_turn_stored_by_the_older_library_still_loads_and_reads_the_same(self):
        messages = ModelMessagesTypeAdapter.validate_python(STORED_BY_2_54)
        parts = [part for message in messages for part in message.parts]
        self.assertEqual([str(part.content) for part in parts if sent_back(part)], ["try x=2", "say good"])
        self.assertEqual([str(part.content) for part in parts if returned(part)], ["done"])

    def test_a_call_that_was_only_sent_back_did_not_succeed(self):
        messages = ModelMessagesTypeAdapter.validate_python(STORED_BY_2_54[:3])
        self.assertFalse(succeeded(messages, "t"))
        self.assertTrue(succeeded(ModelMessagesTypeAdapter.validate_python(STORED_BY_2_54), "t"))


class ReadableToolErrorsTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_call_with_misnamed_fields_is_told_in_plain_lines_what_to_fix(self):
        from pydantic import BaseModel
        from pydantic_ai import Agent
        from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart
        from pydantic_ai.models.function import FunctionModel

        from app.agent.tool_errors import ReadableToolErrors

        class Source(BaseModel):
            materialId: str
            file: str

        calls = [{"sources": [{"file_name": "a.pdf", "material_id": "m1"}]}, {"sources": [{"file": "a.pdf", "materialId": "m1"}]}]

        def answer(messages, info):
            if calls:
                return ModelResponse(parts=[ToolCallPart("propose", calls.pop(0), tool_call_id=f"c{len(calls)}")])
            return ModelResponse(parts=[TextPart("done")])

        agent = Agent(FunctionModel(answer), output_type=str, retries=2, capabilities=[ReadableToolErrors()])

        @agent.tool_plain
        def propose(sources: list[Source]) -> str:
            return "proposed"

        result = await agent.run("go")
        parts = [part for message in result.all_messages() for part in message.parts]
        [told] = [str(part.content) for part in parts if sent_back(part)]
        self.assertIn("sources[0].materialId: Field required (you sent: file_name, material_id)", told)
        self.assertIn("sources[0].file: Field required", told)
        self.assertIn("in a single call", told)
        self.assertEqual([part.content for part in parts if returned(part)], ["proposed"])

    def test_a_long_list_of_problems_is_cut(self):
        from app.agent.tool_errors import MAX_PROBLEMS, explain

        told = explain([{"loc": ("items", i), "msg": "Field required", "type": "missing"} for i in range(20)])
        self.assertTrue(told.startswith("20 problem(s)"))
        self.assertEqual(told.count("\n- "), MAX_PROBLEMS)
