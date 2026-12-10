import json
import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "message": "ok", "data": data})


def problem(status, detail):
    return httpx.Response(status, json={"status": status, "code": "SUBTITLE_INVALID", "detail": detail})


CURRICULUM = {"sections": [{"id": "s1", "title": "Bắt đầu", "lessons": [
    {"id": "v1", "title": "Giới thiệu", "lessonType": "VIDEO"},
    {"id": "v2", "title": "Vòng lặp", "lessonType": "VIDEO"},
    {"id": "v3", "title": "Hàm", "lessonType": "VIDEO"},
    {"id": "v4", "title": "Chưa quay", "lessonType": "VIDEO"},
    {"id": "q1", "title": "Quiz", "lessonType": "QUIZ"},
]}]}

TRACKS = {
    # approved Vietnamese default, plus an English one waiting for review with warnings
    "v1": [{"id": "t1", "languageCode": "vi", "displayName": "Tiếng Việt", "status": "READY", "source": "AI_EDITED",
            "isDefault": True, "reviewedAt": "2026-10-13T09:00:00"},
           {"id": "t2", "languageCode": "en", "displayName": "English", "status": "REVIEW_REQUIRED", "source": "AI_TRANSLATED",
            "isDefault": False, "qualityReport": {"warnings": ["CPS_HIGH"]}}],
    # no subtitles, an earlier generate job failed
    "v2": [],
    # the default track still waits for review
    "v3": [{"id": "t3", "languageCode": "vi", "displayName": "Tiếng Việt", "status": "REVIEW_REQUIRED", "source": "AI_GENERATED",
            "isDefault": True, "qualityReport": {"warnings": []}}],
}
JOBS = {
    "v1": [{"id": "j1", "jobType": "TRANSLATE", "status": "PROCESSING", "targetLanguageCode": "ja", "progressPercent": 40}],
    "v2": [{"id": "j2", "jobType": "GENERATE_DEFAULT", "status": "FAILED", "targetLanguageCode": "auto",
            "errorMessage": "Whisper ran out of memory"}],
    "v3": [],
}


def learning(request: httpx.Request) -> httpx.Response:
    path = request.url.path
    if path.endswith("/draft/curriculum"):
        return ok(CURRICULUM)
    lesson = path.split("/lessons/")[1].split("/")[0]
    if lesson not in TRACKS:
        return problem(404, "Video lesson not found for lessonId: " + lesson)
    return ok(JOBS[lesson] if path.endswith("/jobs") else TRACKS[lesson])


class FakeProposals:
    def __init__(self):
        self.calls = []

    async def __call__(self, type_id, payload):
        self.calls.append((type_id, payload))
        return {"status": "PENDING_APPROVAL", "pendingAction": {"id": "a1", "type": type_id}}


def ctx(handler=learning, lesson_id=None):
    from app.agent.deps import PageContext
    from app.tools.http import ServiceClient

    proposals = FakeProposals()
    deps = SimpleNamespace(user=support.user("i1"), propose=proposals,
                           client=ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler)),
                           context=PageContext(courseId="c1", lessonId=lesson_id))
    return SimpleNamespace(deps=deps), proposals


class SubtitleStatusTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_course_read_gathers_tracks_warnings_jobs_and_failures(self):
        from app.capabilities.instructor.subtitles import subtitles_status

        context, _ = ctx(lesson_id="v2")
        result = await subtitles_status(context)

        lessons = {l["lessonId"]: l for l in result["lessons"]}
        self.assertEqual(set(lessons), {"v1", "v2", "v3", "v4"})
        self.assertEqual(result["lessonOnScreen"], "v2")
        self.assertEqual(lessons["v1"]["tracks"][1]["warnings"], ["CPS_HIGH"])
        self.assertTrue(lessons["v1"]["tracks"][0]["reviewed"])
        self.assertEqual(lessons["v1"]["running"], [{"language": "ja", "kind": "TRANSLATE", "progress": 40}])
        self.assertEqual(lessons["v2"]["failed"], [{"language": "auto", "error": "Whisper ran out of memory"}])
        self.assertFalse(lessons["v4"]["hasVideo"])
        self.assertEqual(result["totals"], {"videoLessons": 4, "withoutSubtitles": 1, "withoutVideo": 1,
                                            "awaitingReview": 2, "withWarnings": 1, "runningJobs": 1})
        self.assertFalse(result["truncated"])

    async def test_this_lesson_reads_only_the_lesson_in_the_editor(self):
        from app.capabilities.instructor.subtitles import subtitles_status

        paths = []

        def handler(request):
            paths.append(request.url.path)
            return learning(request)

        context, _ = ctx(handler, lesson_id="v3")
        result = await subtitles_status(context, "this_lesson")

        self.assertEqual([l["lessonId"] for l in result["lessons"]], ["v3"])
        self.assertFalse(any("/lessons/v1/" in p for p in paths))

    async def test_this_lesson_without_a_lesson_open_asks_again(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.subtitles import subtitles_status

        context, _ = ctx()
        with self.assertRaises(ModelRetry):
            await subtitles_status(context, "this_lesson")

    async def test_a_long_course_is_cut_and_says_so(self):
        from app.capabilities.instructor import subtitles

        many = {"sections": [{"id": "s1", "lessons": [{"id": f"x{i}", "title": str(i), "lessonType": "VIDEO"}
                                                      for i in range(subtitles.MAX_STATUS_LESSONS + 5)]}]}

        def handler(request):
            return ok(many) if request.url.path.endswith("/draft/curriculum") else ok([])

        context, _ = ctx(handler)
        result = await subtitles.subtitles_status(context)
        self.assertEqual(len(result["lessons"]), subtitles.MAX_STATUS_LESSONS)
        self.assertTrue(result["truncated"])


class SubtitleProposalTest(unittest.IsolatedAsyncioTestCase):
    async def test_generate_proposes_only_lessons_that_can_take_a_job(self):
        from app.capabilities.instructor.subtitles import subtitles_propose_generate

        context, proposals = ctx()
        result = await subtitles_propose_generate(context, ["v1", "v2", "v4", "q1", "v2"])

        self.assertEqual(proposals.calls, [("subtitle.generate", {
            "courseId": "c1", "lessons": [{"lessonId": "v2", "title": "Vòng lặp"}], "languageCode": "auto"})])
        reasons = {s["lessonId"]: s["reason"] for s in result["skipped"]}
        self.assertEqual(reasons, {"v1": "already has subtitles", "v4": "no video uploaded yet",
                                   "q1": "not a video lesson of this course"})

    async def test_generate_with_nothing_eligible_proposes_nothing(self):
        from app.capabilities.instructor.subtitles import subtitles_propose_generate

        context, proposals = ctx()
        result = await subtitles_propose_generate(context, ["v1"])

        self.assertFalse(result["proposed"])
        self.assertEqual(proposals.calls, [])

    async def test_a_bad_language_code_is_sent_back(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.subtitles import subtitles_propose_generate

        context, _ = ctx()
        with self.assertRaises(ModelRetry):
            await subtitles_propose_generate(context, ["v2"], "Vietnamese")

    async def test_translate_needs_approved_default_subtitles_and_drops_languages_present(self):
        from app.capabilities.instructor.subtitles import subtitles_propose_translate

        context, proposals = ctx()
        result = await subtitles_propose_translate(context, ["v1", "v2", "v3"], ["en", "ja", "ko"])

        # v1 already has en and is translating ja; only ko is left to propose
        self.assertEqual(proposals.calls, [("subtitle.translate", {
            "courseId": "c1", "lessons": [{"lessonId": "v1", "title": "Giới thiệu", "targets": ["ko"]}]})])
        reasons = {s["lessonId"]: s["reason"] for s in result["skipped"]}
        self.assertEqual(reasons["v2"], "no subtitles to translate from yet")
        self.assertIn("approve them first", reasons["v3"])


class SubtitleExecutorTest(unittest.IsolatedAsyncioTestCase):
    def client(self, handler):
        from app.tools.http import ServiceClient

        return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(handler))

    async def test_generate_posts_once_per_lesson_and_skips_what_learning_refuses(self):
        from app.capabilities.instructor.subtitles import SubtitleGenerate, _generate

        sent = []

        def handler(request):
            sent.append((request.url.path, request.headers.get("Authorization"), json.loads(request.content)))
            if "/lessons/v1/" in request.url.path:
                return problem(409, "Subtitle AI job already exists for language: auto")
            return ok({"id": "job-9", "status": "QUEUED"})

        payload = SubtitleGenerate.model_validate({"courseId": "c1", "languageCode": "vi", "lessons": [
            {"lessonId": "v1", "title": "Giới thiệu"}, {"lessonId": "v2", "title": "Vòng lặp"}]})
        result = await _generate(payload, "assistant-action:a1:v1", "t", self.client(handler))

        self.assertEqual([p for p, _, _ in sent], ["/api/v1/courses/c1/lessons/v1/videos/subtitles/ai/default",
                                                   "/api/v1/courses/c1/lessons/v2/videos/subtitles/ai/default"])
        self.assertTrue(all(auth == "Bearer exchanged:t" for _, auth, _ in sent))
        self.assertEqual(sent[1][2], {"languageCode": "vi"})
        self.assertEqual((result["started"], result["skipped"], result["failed"]), (1, 1, 0))
        self.assertEqual(result["lessons"][1]["jobIds"], ["job-9"])

    async def test_one_failing_lesson_does_not_stop_the_others(self):
        from app.capabilities.instructor.subtitles import SubtitleTranslate, _translate

        bodies = []

        def handler(request):
            bodies.append(json.loads(request.content))
            if "/lessons/v1/" in request.url.path:
                return httpx.Response(500, json={"status": 500, "detail": "boom"})
            return ok([{"id": "job-1"}, {"id": "job-2"}])

        payload = SubtitleTranslate.model_validate({"courseId": "c1", "lessons": [
            {"lessonId": "v1", "title": "a", "targets": ["en"]}, {"lessonId": "v2", "title": "b", "targets": ["en", "ja"]}]})
        result = await _translate(payload, "assistant-action:a1:v1", "t", self.client(handler))

        self.assertEqual(bodies[1], {"targetLanguageCodes": ["en", "ja"]})
        self.assertEqual((result["started"], result["failed"]), (1, 1))
        self.assertEqual(result["lessons"][1]["jobIds"], ["job-1", "job-2"])
        self.assertNotIn("retryable", result["lessons"][0])

    async def test_nothing_started_fails_the_run_so_it_is_retried(self):
        from app.capabilities.instructor.subtitles import SubtitleGenerate, _generate
        from app.tools.http import ToolHttpError

        payload = SubtitleGenerate.model_validate({"courseId": "c1", "lessons": [{"lessonId": "v1", "title": "a"}]})
        with self.assertRaises(ToolHttpError) as raised:
            await _generate(payload, "k", "t", self.client(lambda request: httpx.Response(503, json={"detail": "down"})))
        self.assertTrue(raised.exception.retryable)

    async def test_an_approved_card_cannot_hold_more_than_thirty_lessons(self):
        from pydantic import ValidationError

        from app.capabilities.instructor.subtitles import SubtitleGenerate

        with self.assertRaises(ValidationError):
            SubtitleGenerate.model_validate({"courseId": "c1", "lessons": [{"lessonId": f"v{i}"} for i in range(31)]})


class SubtitleCapabilityTest(unittest.TestCase):
    def test_registered_for_the_course_page_with_both_action_kinds(self):
        from app.agent.registry import registry
        import app.capabilities  # noqa: F401

        capability = registry.get("instructor.subtitles")
        self.assertEqual(capability.placements, frozenset({"instructor_course"}))
        self.assertEqual(capability.action_types, frozenset({"subtitle.generate", "subtitle.translate"}))
