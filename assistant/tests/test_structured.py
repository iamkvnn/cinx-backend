"""Structured output natively where the provider takes it, through the prompt where it does not."""

import json
import unittest

from pydantic import BaseModel
from pydantic_ai.exceptions import ModelHTTPError
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel
from pydantic_ai.profiles import ModelProfile

from app.llm import structured


class Pick(BaseModel):
    name: str


def model(refusal: int | None, seen: list[str], label: str):
    def answer(messages, info):
        mode = info.model_request_parameters.output_mode
        seen.append(mode)
        if mode == "native" and refusal:
            raise ModelHTTPError(refusal, label, "no")
        return ModelResponse(parts=[TextPart(json.dumps({"name": "x"}))])

    return FunctionModel(answer, model_name=label, profile=ModelProfile(supports_json_schema_output=True))


class StructuredTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        structured._prompted.clear()

    async def ask(self, m):
        return (await structured.ask(m, Pick, "pick", "go")).name

    async def test_a_provider_that_takes_the_schema_is_asked_natively(self):
        seen: list[str] = []
        self.assertEqual(await self.ask(model(None, seen, "native-ok")), "x")
        self.assertEqual(seen, ["native"])

    async def test_a_refusal_moves_to_the_prompt_and_is_remembered(self):
        seen: list[str] = []
        m = model(400, seen, "refuses")
        await self.ask(m)
        await self.ask(m)
        self.assertEqual(seen, ["native", "prompted", "prompted"])

    async def test_a_busy_provider_is_not_a_refusal(self):
        seen: list[str] = []
        with self.assertRaises(ModelHTTPError):
            await self.ask(model(429, seen, "busy"))
        self.assertEqual((seen, structured._prompted), (["native"], set()))


if __name__ == "__main__":
    unittest.main()
