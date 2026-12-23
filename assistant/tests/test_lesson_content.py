import unittest
from types import SimpleNamespace

import httpx

from tests import support

CURRICULUM = {"sections": [{"id": "s1", "title": "A", "lessons": [
    {"id": "q1", "title": "Quiz", "lessonType": "QUIZ"},
    {"id": "v1", "title": "Video", "lessonType": "VIDEO"},
]}]}


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "ok", "data": data})


def ctx(handler):
    from app.agent.deps import PageContext
    from app.tools.http import ServiceClient

    client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))
    return SimpleNamespace(deps=SimpleNamespace(user=support.user("i1"), client=client, context=PageContext(courseId="c1")))


class LessonContentTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_quiz_is_read_as_questions_with_their_answers(self):
        from app.capabilities.instructor.lesson_content import learning_read_lesson

        def handler(request):
            if request.url.path.endswith("/draft/curriculum"):
                return ok(CURRICULUM)
            return ok([{"questionText": "2+2?", "options": [{"optionText": "4", "isCorrect": True}, {"optionText": "5", "isCorrect": False}]}])

        read = await learning_read_lesson(ctx(handler), "q1")
        self.assertEqual(read["lessonType"], "QUIZ")
        self.assertEqual([o["correct"] for o in read["questions"][0]["options"]], [True, False])

    async def test_a_video_is_read_as_its_transcript_and_in_video_questions(self):
        from app.capabilities.instructor.lesson_content import learning_read_lesson

        def handler(request):
            path = request.url.path
            if path.endswith("/draft/curriculum"):
                return ok(CURRICULUM)
            if path.endswith("/subtitles"):
                return ok([{"id": "t1", "languageCode": "vi", "isDefault": True}])
            if path.endswith("/content"):
                return ok({"subtitleId": "t1", "content": "WEBVTT\n\n1\n00:00:01.000 --> 00:00:03.000\nXin chào\n"})
            return ok([{"timestampSeconds": 30, "questionText": "Ý chính?", "options": []}])

        read = await learning_read_lesson(ctx(handler), "v1")
        self.assertIn("Xin chào", read["transcript"]["text"])
        self.assertNotIn("-->", read["transcript"]["text"])
        self.assertEqual(read["inVideoQuestions"][0]["atSeconds"], 30)

    async def test_a_lab_is_read_with_its_kind_and_its_addresses(self):
        from app.capabilities.instructor.lesson_content import learning_read_lesson

        def handler(request):
            if request.url.path.endswith("/draft/curriculum"):
                return ok({"sections": [{"id": "s1", "lessons": [{"id": "l1", "title": "Lab", "lessonType": "LAB"}]}]})
            return ok({"draft": {"kind": "ENVIRONMENT", "imageId": "ubuntu-node", "statement": "curl http://127.0.0.1/"}})

        read = await learning_read_lesson(ctx(handler), "l1")
        self.assertEqual("ENVIRONMENT", read["kind"])
        self.assertIn("127.0.0.1", read["statement"])

    async def test_an_unknown_lesson_is_said_so(self):
        from app.capabilities.instructor.lesson_content import learning_read_lesson

        read = await learning_read_lesson(ctx(lambda request: ok(CURRICULUM)), "nope")
        self.assertIn("error", read)


if __name__ == "__main__":
    unittest.main()
