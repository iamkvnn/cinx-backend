"""The router: one model call that sees the page, the talk so far and the message, with a fallback when it fails."""

import json
import unittest
from types import SimpleNamespace

from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelRequest, ModelResponse, TextPart, UserPromptPart
from pydantic_ai.models.function import FunctionModel

from app.agent import router
from app.agent.persona import Placement
from app.llm import structured

HOME, LESSON, LAB = Placement.HOME.value, Placement.LESSON_PLAYER.value, Placement.LAB_PLAYER.value
IDS = ("learner.policy_qa", "learner.course_search", "learner.lesson_tutor", "learner.lab_tutor")
CAPABILITIES = {cid: SimpleNamespace(id=cid, title=cid, description=cid) for cid in IDS}


class RouterTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        structured._prompted.clear()
        self.answers = ["learner.course_search"]
        self.new_path = False
        self.asked: list[str] = []

        def pick(messages, info):
            self.asked.append(f"{info.instructions}\n{messages[0].parts[-1].content}")
            answer = self.answers.pop(0) if len(self.answers) > 1 else self.answers[0]
            if answer is None:
                raise RuntimeError("provider down")
            return ModelResponse(parts=[TextPart(json.dumps({"capability_id": answer, "new_path": self.new_path,
                                                                  "question": "chính sách khi mua nhầm"}))])

        self.model = FunctionModel(pick)

    async def route(self, message="zzz", placement=HOME, current=None, history=(), available=CAPABILITIES):
        return await router.route(message, available, placement, current, history, self.model, RunUsage())

    async def test_the_model_picks_from_the_message_the_talk_and_the_page(self):
        talk = [ModelRequest(parts=[UserPromptPart("chính sách hoàn tiền")]), ModelResponse(parts=[TextPart("Trong 7 ngày.")])]
        self.answers, self.new_path = ["learner.policy_qa"], True
        chosen = await self.route("mua nhầm thì sao", LESSON, "learner.policy_qa", talk)
        self.assertEqual(chosen, router.Route("learner.policy_qa", "model", True, "chính sách khi mua nhầm"))
        self.assertEqual(len(self.asked), 1)
        for seen in ("mua nhầm thì sao", "chính sách hoàn tiền", "Trong 7 ngày.", "Page: lesson_player",
                     "Capability in use: learner.policy_qa", "belongs to learner.lesson_tutor"):
            self.assertIn(seen, self.asked[0])

    async def test_none_is_an_answer(self):
        self.answers = ["none"]
        self.assertEqual(await self.route("cảm ơn", current="learner.policy_qa"), router.Route(None, "model"))

    async def test_a_made_up_id_is_asked_again(self):
        self.answers = ["learner.refund", "learner.policy_qa"]
        self.assertEqual((await self.route()).capability_id, "learner.policy_qa")
        self.assertEqual(len(self.asked), 2)

    async def test_one_capability_needs_no_call(self):
        chosen = await self.route(available={"learner.policy_qa": CAPABILITIES["learner.policy_qa"]})
        self.assertEqual((chosen.how, self.asked), ("single", []))

    async def test_a_failed_call_falls_back_to_the_conversation_then_the_page(self):
        self.answers = [None]
        for placement, current, expected in ((LAB, "learner.policy_qa", "learner.policy_qa"),
                                             (LAB, None, "learner.lab_tutor"), (LESSON, None, "learner.lesson_tutor"),
                                             (HOME, None, None)):
            self.assertEqual(await self.route(placement=placement, current=current), router.Route(expected, "failed"))


if __name__ == "__main__":
    unittest.main()
