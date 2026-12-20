import unittest

from tests import support


# A path whose outline names two phases while only the first has lessons: still being built.
PARTIAL_PATH = {"title": "P", "outline": ["Nền tảng", "Nâng cao"],
                "items": [{"courseId": "c1", "lessonId": "c1-l1", "phase": "Nền tảng"}]}


class DraftIncompleteAtApproveTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        import app.capabilities  # noqa: F401  registers learning_path.create with its readiness rule

        self.sessions = await support.memory_store(self)
        self.runs: list[str] = []

    async def runner(self, action_id, token):
        self.runs.append(action_id)

    # TC-AI-03-02.1
    async def test_approving_a_path_still_being_built_is_refused_and_stays_pending(self):
        from app.actions.entities import PendingAction
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        async with self.sessions() as db:
            action = await ActionService(db).propose(
                type_id="learning_path.create", payload=PARTIAL_PATH, actor=support.user("u1"), persona="learner",
                capability_id="learner.learning_path", allowed_types=frozenset({"learning_path.create"}), session_id=None,
            )
        async with self.sessions() as db:
            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, self.runner).approve(action.id, support.user("u1", token="approver"), 1)
        self.assertEqual((raised.exception.status, raised.exception.code), (409, "DRAFT_INCOMPLETE"))
        async with self.sessions() as db:
            row = await db.get(PendingAction, action.id)
        self.assertEqual((row.status, row.decided_by), ("PENDING", None))
        self.assertEqual(self.runs, [], "an unfinished draft must not reach the learning service")


if __name__ == "__main__":
    unittest.main()
