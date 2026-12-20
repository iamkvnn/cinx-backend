import unittest

from tests import support


class AcceptPolicyTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)

    # TC-AI-05-02
    async def test_only_the_current_policy_version_can_be_accepted(self):
        from app.core.config import settings
        from app.governance.entities import AiPolicyAcceptance
        from app.governance.service import GovernanceService

        stale = settings.AI_POLICY_VERSION + 1
        async with self.sessions() as db:
            with self.assertRaises(ValueError):
                await GovernanceService(db).accept_policy("u1", stale)
        async with self.sessions() as db:
            self.assertIsNone(await db.get(AiPolicyAcceptance, ("u1", stale)))
            await GovernanceService(db).accept_policy("u1", settings.AI_POLICY_VERSION)
            self.assertIsNotNone(await db.get(AiPolicyAcceptance, ("u1", settings.AI_POLICY_VERSION)))
