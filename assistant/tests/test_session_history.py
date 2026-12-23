import unittest
from datetime import datetime, timedelta, timezone
from unittest.mock import patch

import httpx

from tests import support


def learning(allowed: bool = True):
    """The learner still takes part in (or not), and the instructor still edits, any course asked about."""
    from app.tools.http import ServiceClient

    def handler(request):
        if request.url.path.startswith("/api/v1/learning/instructor/courses/"):
            return httpx.Response(200, json={"success": True, "message": "", "data": {}})
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "unknown"})

    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(support.course_access(handler, allowed)))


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
                                    title=placement, course_id="c1" if placement == "lesson_player" else None,
                                    created_at=at, updated_at=at - timedelta(minutes=index)))
            db.add(AgentSession(id="s-other-user", user_id="u2", persona="learner", placement="lesson_player",
                                title="other", created_at=at, updated_at=at))
            await db.commit()

    async def listed(self, placement, course_id=None, allowed=True):
        from app.api.chat import chat_service, list_sessions

        with patch.object(chat_service, "client", learning(allowed)):
            async with self.sessions() as db:
                body = await list_sessions(limit=20, placement=placement, scope_id=None, course_id=course_id, db=db,
                                           user=self.user)
        return [item["id"] for item in body["items"]]

    async def test_a_course_lists_only_its_own_instructor_conversation(self):
        from app.agent.persona import Placement
        from app.sessions.entities import AgentSession

        async with self.sessions() as db:
            row = await db.get(AgentSession, "s-instructor_studio")
            row.course_id = "c1"
            await db.commit()
        self.assertEqual(await self.listed(Placement.INSTRUCTOR_STUDIO, "c1"), ["s-instructor_studio"])
        self.assertEqual(await self.listed(Placement.INSTRUCTOR_STUDIO, "c2"), [])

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

    async def test_a_course_the_learner_lost_hides_its_conversation(self):
        self.assertEqual(await self.listed(None, allowed=False), ["s-home", "s-course_page", "s-instructor_studio"])
