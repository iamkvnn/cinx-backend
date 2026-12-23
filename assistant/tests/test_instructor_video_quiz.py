import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "data": data})


VTT = """WEBVTT

00:00:00.000 --> 00:00:16.000
Fluency means you keep talking.

00:00:16.000 --> 00:00:32.000
Vocabulary means you vary your words.
"""


def learning(tracks=None, asked=None, posted=None):
    asked = [] if asked is None else asked

    def handler(request):
        path = request.url.path
        if path.endswith("/draft/curriculum"):
            return ok({"sections": [{"id": "s1", "lessons": [{"id": "v1", "title": "Intro", "lessonType": "VIDEO"}]}]})
        if path.endswith("/videos"):
            return ok({"duration": 60})
        if path.endswith("/subtitles"):
            return ok([{"id": "t1", "status": "READY", "languageCode": "en", "isDefault": True}] if tracks is None else tracks)
        if path.endswith("/content"):
            return ok({"content": VTT})
        if path.endswith("/questions"):
            if request.method == "POST":
                posted.append(request.content)
                return ok({"id": "q"})
            return ok(asked)
        return httpx.Response(404, json={"success": False})

    return handler


class Proposals:
    def __init__(self):
        self.calls = []

    async def __call__(self, type_id, payload):
        self.calls.append((type_id, payload))
        return {"status": "PENDING_APPROVAL"}


def ctx(handler, lesson_id="v1"):
    from app.agent.deps import PageContext
    from app.tools.http import ServiceClient

    proposals = Proposals()
    deps = SimpleNamespace(user=support.user("i1"), propose=proposals,
                           client=ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler)),
                           context=PageContext(courseId="c1", lessonId=lesson_id))
    return SimpleNamespace(deps=deps), proposals


def question(at, text="What is fluency?"):
    from app.capabilities.instructor.video_quiz import VideoQuestion

    return VideoQuestion(questionText=text, questionType="SINGLE_CHOICE", timestampSeconds=at,
                         options=[{"optionText": "a", "isCorrect": True}, {"optionText": "b", "isCorrect": False}])


class VideoQuizTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_read_gives_timed_blocks_and_the_questions_already_asked(self):
        from app.capabilities.instructor.video_quiz import video_quiz_read

        context, _ = ctx(learning(asked=[{"timestampSeconds": 5, "questionText": "Old?"}]))
        result = await video_quiz_read(context)

        self.assertEqual([b["endSeconds"] for b in result["transcript"]], [16, 32])
        self.assertEqual(result["existingQuestions"][0]["atSeconds"], 5)

    async def test_a_live_course_without_a_draft_reads_the_published_lessons(self):
        from app.capabilities.instructor.video_quiz import video_quiz_read

        base = learning()

        def handler(request):
            path = request.url.path
            if path.endswith("/draft/curriculum"):
                return httpx.Response(404, json={"success": False, "error": {"code": "RESOURCE_NOT_FOUND"}})
            if path.endswith("/c1/curriculum"):
                return ok({"sections": [{"id": "s1", "lessons": [{"id": "v1", "title": "Intro", "lessonType": "VIDEO"}]}]})
            return base(request)

        context, _ = ctx(handler)
        result = await video_quiz_read(context)

        self.assertEqual(result["title"], "Intro")

    async def test_no_approved_subtitles_means_no_transcript(self):
        from app.capabilities.instructor.video_quiz import video_quiz_read

        context, _ = ctx(learning(tracks=[]))
        result = await video_quiz_read(context)

        self.assertEqual(result["subtitles"], "none")
        self.assertNotIn("transcript", result)

    async def test_questions_are_proposed_in_time_order(self):
        from app.capabilities.instructor.video_quiz import video_quiz_propose

        context, proposals = ctx(learning())
        await video_quiz_propose(context, [question(32, "B?"), question(16, "A?")])

        type_id, payload = proposals.calls[0]
        self.assertEqual(type_id, "video.add_questions")
        self.assertEqual([q["timestampSeconds"] for q in payload["questions"]], [16, 32])

    async def test_a_time_past_the_end_or_beside_another_question_is_sent_back(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.video_quiz import video_quiz_propose

        context, proposals = ctx(learning(asked=[{"timestampSeconds": 30, "questionText": "Old?"}]))
        for at in (61, 35):
            with self.assertRaises(ModelRetry):
                await video_quiz_propose(context, [question(at)])
        self.assertEqual(proposals.calls, [])

    async def test_a_rerun_adds_only_what_the_lesson_does_not_ask_yet(self):
        from app.actions.types import action_types
        from app.capabilities.instructor.video_quiz import VideoQuestions
        from app.tools.http import ServiceClient

        posted = []
        client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(
            learning(asked=[{"timestampSeconds": 16, "questionText": "A?"}], posted=posted)))
        payload = VideoQuestions(courseId="c1", lessonId="v1", durationSeconds=60,
                                 questions=[question(16, "A?"), question(32, "B?")])
        result = await action_types.get("video.add_questions").execute(payload, "k", "token", client)

        self.assertEqual(result["added"], 1)
        self.assertEqual(len(posted), 1)
