import unittest
from datetime import datetime, timedelta, timezone

from tests import support


class SessionHistoryTest(unittest.IsolatedAsyncioTestCase):
    """Each panel lists only the conversations it can continue: a persona's own, and per learner panel."""

    async def asyncSetUp(self):
        from app.sessions.entities import AgentSession

        self.sessions = await support.memory_store(self)
        self.user = support.user("u1", permissions={*support.LEARNER_PERMISSIONS, "assistant.agent.use.instructor"})
        at = datetime.now(timezone.utc)
        async with self.sessions() as db:
            for index, (persona, placement) in enumerate(
                [("learner", "lesson_player"), ("learner", "home"), ("learner", "course_page"), ("instructor", "instructor_studio")]
            ):
                db.add(AgentSession(id=f"s-{placement}", user_id="u1", persona=persona, placement=placement,
                                    title=placement, created_at=at, updated_at=at - timedelta(minutes=index)))
            db.add(AgentSession(id="s-other-user", user_id="u2", persona="learner", placement="lesson_player",
                                title="other", created_at=at, updated_at=at))
            await db.commit()

    async def listed(self, placement):
        from app.api.chat import list_sessions

        async with self.sessions() as db:
            return [item["id"] for item in (await list_sessions(limit=20, placement=placement, db=db, user=self.user))["items"]]

    async def test_the_tutor_lists_only_conversations_from_the_player(self):
        from app.agent.persona import Placement

        self.assertEqual(await self.listed(Placement.LESSON_PLAYER), ["s-lesson_player"])

    async def test_the_learner_drawer_lists_its_own_pages_but_not_the_player(self):
        from app.agent.persona import Placement

        self.assertEqual(await self.listed(Placement.HOME), ["s-home", "s-course_page"])

    async def test_the_instructor_panel_lists_only_instructor_conversations(self):
        from app.agent.persona import Placement

        self.assertEqual(await self.listed(Placement.INSTRUCTOR_STUDIO), ["s-instructor_studio"])

    async def test_without_a_placement_every_own_conversation_is_listed(self):
        self.assertEqual(len(await self.listed(None)), 4)
