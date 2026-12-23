"""A live course with no draft yet reads as its published copy (learning makes the draft on the first write)."""

import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "data": data})


def live(paths):
    def handler(request):
        path = request.url.path
        paths.append(path)
        if "/draft" in path:
            return httpx.Response(404, json={"success": False, "error": {"code": "RESOURCE_NOT_FOUND"}})
        if path.endswith("/curriculum"):
            return ok({"sections": [{"id": "s1", "title": "One", "lessons": [
                {"id": "v1", "title": "Intro", "lessonType": "VIDEO"}]}]})
        return ok({"title": "Live course", "publishStatus": "APPROVED"})

    return handler


def client_of(handler):
    from app.tools.http import ServiceClient

    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))


class LiveCourseReadTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_course_and_curriculum_tools_read_the_published_copy(self):
        from app.agent.deps import PageContext
        from app.capabilities.instructor.common import learning_get_course_draft, learning_get_draft_curriculum

        deps = SimpleNamespace(user=support.user("i1"), client=client_of(live([])), context=PageContext(courseId="c1"))
        context = SimpleNamespace(deps=deps)

        self.assertEqual((await learning_get_course_draft(context))["title"], "Live course")
        self.assertEqual((await learning_get_draft_curriculum(context))["sections"][0]["lessons"][0]["lessonId"], "v1")

    async def test_a_lesson_draft_finds_the_published_lesson(self):
        from app.lesson_drafts.service import lesson_in_course

        lesson = await lesson_in_course(client_of(live([])), support.user("i1"), "c1", "v1")

        self.assertEqual(lesson, {"title": "Intro", "lessonType": "VIDEO", "section": "One"})

    async def test_a_refusal_on_the_draft_is_not_read_around(self):
        from app.tools.course import editable_or_published
        from app.tools.http import ToolHttpError

        paths = []

        def handler(request):
            paths.append(request.url.path)
            return httpx.Response(403, json={"success": False, "error": {"code": "FORBIDDEN"}})

        with self.assertRaises(ToolHttpError):
            await editable_or_published(client_of(handler), "token", "c1")
        self.assertEqual(len(paths), 1)


class ThisLessonRuleTest(unittest.TestCase):
    def test_an_instructor_on_a_lesson_is_told_this_lesson_is_the_open_one(self):
        from app.agent.deps import PageContext
        from app.agent.persona import Persona
        from app.agent.prompts import _page

        def page(persona, **context):
            return _page(SimpleNamespace(context=PageContext(**context), persona=persona, attachments=[]))

        self.assertIn("the lesson open now", page(Persona.INSTRUCTOR, lessonId="v1"))
        self.assertNotIn("the lesson open now", page(Persona.INSTRUCTOR, courseId="c1"))
        self.assertNotIn("the lesson open now", page(Persona.LEARNER, lessonId="v1"))

    def test_only_staff_are_told_to_look_for_another_capability_first(self):
        from app.agent.persona import Persona
        from app.agent.prompts import _select_rule

        def rule(persona, routed):
            return _select_rule(SimpleNamespace(persona=persona, routed=routed, preloaded=False))

        for routed in (True, False):
            self.assertIn("cannot be done", rule(Persona.INSTRUCTOR, routed))
            self.assertNotIn("cannot be done", rule(Persona.LEARNER, routed))


class MaterialPassagesTest(unittest.TestCase):
    def test_the_saved_excerpts_are_numbered_like_the_source_list_and_lose_their_locator(self):
        from app.api.chat import material_passages

        def part(name, content, kind="tool-return"):
            return {"parts": [{"part_kind": kind, "tool_name": name, "content": content}]}

        hit = {"materialId": "m1", "segment": 0, "excerpt": "[§1] Marking criteria"}
        messages = [part("materials_search", {"found": True, "results": [hit]}),
                    part("materials_search", {"found": True, "results": [hit]}),
                    part("learning_read_lesson", {"results": [hit]}),
                    part("materials_search", "Unavailable", "retry-prompt")]

        self.assertEqual(material_passages(messages), [{"id": "m1", "segment": 1, "text": "Marking criteria"}])
        self.assertEqual(material_passages(None), [])
