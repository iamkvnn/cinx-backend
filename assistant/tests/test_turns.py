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


class StopAtStepLimitTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_chosen_capability_gets_one_last_request_without_tools(self):
        from types import SimpleNamespace

        from pydantic_ai import Agent
        from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart
        from pydantic_ai.models.function import FunctionModel

        from app.agent.waiting import StopAtStepLimit

        offered = []

        def reply(messages, info):
            offered.append(len(info.function_tools))
            if info.function_tools:
                return ModelResponse(parts=[ToolCallPart("look", {"page": len(offered)})])
            return ModelResponse(parts=[TextPart("done")])

        agent = Agent(FunctionModel(reply), output_type=str, capabilities=[StopAtStepLimit()])

        @agent.tool_plain
        def look(page: int) -> str:
            return "nothing"

        deps = SimpleNamespace(selected=SimpleNamespace(max_model_requests=3))
        result = await agent.run("hi", deps=deps)
        self.assertEqual("done", result.output)
        self.assertEqual([1, 1, 0], offered)


class StopRepeatingTest(unittest.IsolatedAsyncioTestCase):
    async def test_after_two_identical_calls_the_next_reply_gets_no_tools(self):
        from pydantic_ai import Agent
        from pydantic_ai.messages import ModelResponse, TextPart, ToolCallPart
        from pydantic_ai.models.function import FunctionModel

        from app.agent.waiting import StopRepeating

        offered: list[int] = []

        def reply(messages, info):
            offered.append(len(info.function_tools))
            if info.function_tools:
                return ModelResponse(parts=[ToolCallPart("look", {"q": "x"}, tool_call_id=f"c{len(offered)}")])
            return ModelResponse(parts=[TextPart("done")])

        agent = Agent(FunctionModel(reply), output_type=str, capabilities=[StopRepeating()])

        @agent.tool_plain
        def look(q: str) -> str:
            return "nothing"

        self.assertEqual((await agent.run("go")).output, "done")
        self.assertEqual(offered, [1, 1, 0])

    async def test_the_same_call_with_other_arguments_or_in_a_new_turn_is_no_repeat(self):
        from pydantic_ai.messages import ModelRequest, ModelResponse, ToolCallPart, ToolReturnPart, UserPromptPart

        from app.agent.waiting import repeats

        def step(q, n):
            return [ModelResponse(parts=[ToolCallPart("look", {"q": q}, tool_call_id=f"c{n}")]),
                    ModelRequest(parts=[ToolReturnPart("look", "nothing", tool_call_id=f"c{n}")])]

        self.assertTrue(repeats(step("x", 1) + step("x", 2)))
        self.assertFalse(repeats(step("x", 1) + step("y", 2)))
        new_turn = step("x", 1)
        new_turn[1] = ModelRequest(parts=[*new_turn[1].parts, UserPromptPart("again")])
        self.assertFalse(repeats(new_turn + step("x", 2)))
