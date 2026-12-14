"""The router: examples and embeddings first, then where the conversation is, the page, and one model call."""

import json
import unittest
from types import SimpleNamespace

from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelResponse, TextPart
from pydantic_ai.models.function import FunctionModel

from app.agent import router
from app.agent.persona import Placement
from tests import support

HOME, LESSON = Placement.HOME.value, Placement.LESSON_PLAYER.value


def capability(cid: str, *examples: str):
    return SimpleNamespace(id=cid, title=cid, description=cid, examples=examples)


CAPABILITIES = {c.id: c for c in (capability("learner.policy_qa", "refund money policy"),
                                  capability("learner.course_search", "find a course"),
                                  capability("learner.lesson_tutor", "explain this part"))}


class RouterTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        router._vectors.clear()
        self.embedder = support.FakeEmbedder()
        self.asked = 0

        def pick(messages, info):
            self.asked += 1
            return ModelResponse(parts=[TextPart(json.dumps({"capability_id": "learner.course_search"}))])

        self.model = FunctionModel(pick)

    async def route(self, message, placement=HOME, last=None, available=CAPABILITIES):
        return await router.route(message, available, placement, last, self.embedder, self.model, RunUsage())

    async def test_a_clear_match_is_decided_without_the_model(self):
        chosen = await self.route("refund money policy")
        self.assertEqual((chosen.capability_id, chosen.how), ("learner.policy_qa", "embedding"))
        self.assertEqual(self.asked, 0)

    async def test_an_unclear_message_stays_where_the_conversation_is_then_takes_the_page(self):
        self.assertEqual((await self.route("zzz", last="learner.policy_qa")).how, "keep")
        chosen = await self.route("zzz", placement=LESSON)
        self.assertEqual((chosen.capability_id, chosen.how), ("learner.lesson_tutor", "page"))
        self.assertEqual(self.asked, 0)

    async def test_with_nothing_else_to_go_on_the_model_picks(self):
        chosen = await self.route("zzz")
        self.assertEqual((chosen.capability_id, chosen.how), ("learner.course_search", "model"))
        self.assertEqual(self.asked, 1)

    async def test_one_capability_needs_no_embedding(self):
        chosen = await self.route("zzz", available={"learner.policy_qa": CAPABILITIES["learner.policy_qa"]})
        self.assertEqual((chosen.how, self.embedder.calls), ("single", 0))

    async def test_an_embedding_server_that_is_down_leaves_the_choice_to_the_agent(self):
        self.embedder = support.FakeEmbedder(fail=True)
        chosen = await self.route("refund money policy")
        self.assertEqual((chosen.capability_id, chosen.how), (None, "failed"))


if __name__ == "__main__":
    unittest.main()
