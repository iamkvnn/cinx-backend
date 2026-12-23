import unittest

import httpx

from tests import support


def returned(tool, content):
    from pydantic_ai.messages import ModelRequest, ToolReturnPart

    return [ModelRequest(parts=[ToolReturnPart(tool, content, "c1")])]


FULL = "x" * 690


class TimeCitationTest(unittest.TestCase):
    def check(self, answer, turn):
        from app.agent import citations

        return citations.check(answer, turn, frozenset({citations.TIME}))

    def test_a_moment_inside_the_returned_cue_window_passes(self):
        turn = returned("learning_get_lesson_transcript",
                        {"cues": [{"at": "02:00", "text": "a"}, {"at": "02:40", "text": "b"}, {"at": "03:10", "text": "c"}]})
        for answer in ("Ở [02:00] bài nói a.", "Đoạn [02:25] giải thích b.", "Cuối cùng [03:20] là c.", "Không trích dẫn."):
            with self.subTest(answer=answer):
                self.assertIsNone(self.check(answer, turn))
        self.assertIsNotNone(self.check("Ở [05:00] bài nói d.", turn))
        self.assertIsNotNone(self.check("Ở [01:00] bài nói d.", turn))

    def test_a_full_passage_spans_beyond_its_opening_mark_but_not_forever(self):
        turn = returned("learning_search_course_transcripts",
                        {"results": [{"lessonId": "l2", "lessonTitle": "Bài 2", "excerpt": f"[1:02:10] {FULL}"}]})
        self.assertIsNone(self.check("Xem (Bài 2, [1:02:10]) và [1:03:30].", turn))
        self.assertIsNotNone(self.check("Xem (Bài 2, [1:10:00]).", turn))
        self.assertIsNotNone(self.check("Xem [12:10].", turn))

    def test_the_last_passage_of_a_video_runs_to_its_end(self):
        from app.knowledge.transcripts import passages

        vtt = ("WEBVTT\n\n00:00:01.000 --> 00:00:04.000\nException handler bắt lỗi\n\n"
               "00:03:40.000 --> 00:03:45.000\nRestControllerAdvice gom xử lý lỗi")
        excerpt = passages(vtt)[0]
        turn = returned("lesson_transcript_search", {"results": [{"lessonId": "l1", "excerpt": excerpt}]})
        self.assertIsNone(self.check("RestControllerAdvice ở [03:40].", turn))

    def test_a_moment_must_belong_to_the_lesson_it_is_said_about(self):
        turn = (returned("learning_get_lesson_transcript",
                         {"lessonId": "l22", "cues": [{"at": "00:05", "text": "a"}, {"at": "03:00", "text": "b"}]})
                + returned("learning_search_course_transcripts", {"results": [
                    {"lessonId": "l31", "lessonTitle": "Bài 3.1: Đọc và ghi file", "excerpt": "[00:05] mở file [01:15] chế độ a"}]}))
        for answer in ("Bài 3.1: Đọc và ghi file nói ở [01:15].", "Ở [01:15] của bài 3.1 có nói.",
                       "Bài 3.1 nói ở [01:15], còn bài này nói range ở [02:10].", "range(5) ở [02:10].",
                       "Bài 2.2 nói ở [02:10]."):
            with self.subTest(answer=answer):
                self.assertIsNone(self.check(answer, turn))
        self.assertIsNotNone(self.check("Ở bài này, chế độ a nói ở [09:00].", turn))
        self.assertIsNotNone(self.check("range nói ở [09:00].", turn))

    def test_a_follow_up_may_cite_what_an_earlier_turn_returned(self):
        from pydantic_ai.messages import ModelRequest, ModelResponse, TextPart, UserPromptPart

        earlier = [ModelRequest(parts=[UserPromptPart("Bài nói gì?")]),
                   *returned("learning_get_lesson_transcript", {"cues": [{"at": "02:00", "text": "a"}]}),
                   ModelResponse(parts=[TextPart("Ở [02:00] bài nói a.")])]
        follow_up = [ModelRequest(parts=[UserPromptPart("Viết ngắn lại")])]
        self.assertIsNone(self.check("[02:00]: a.", earlier + follow_up))

    def test_brackets_that_are_not_citations_are_left_alone(self):
        self.assertIsNone(self.check("Lấy arr[1:30] rồi in ra.", []))

    def test_without_any_transcript_a_moment_is_wrong_and_the_correction_says_so(self):
        correction = self.check("Ở [00:05] bài nói vậy.", [])
        self.assertIn("[00:05]", correction.message)
        self.assertIn("No transcript was returned", correction.message)

    def test_the_correction_lists_what_was_returned_and_the_fallback_drops_only_the_wrong_ones(self):
        turn = returned("learning_get_lesson_transcript", {"cues": [{"at": "00:05", "text": "a"}]})
        correction = self.check("Ở [00:05] bài nói a, còn (Bài 3, [09:00]) nói b. Xem [09:30].", turn)
        self.assertIn("(Bài 3, [09:00])", correction.message)
        self.assertIn("[00:05]–[00:05]", correction.message)
        self.assertEqual(correction.fallback, "Ở [00:05] bài nói a, còn nói b. Xem.")


class PageCitationTest(unittest.TestCase):
    def check(self, answer):
        from app.agent import citations

        turn = returned("materials_search", {"found": True, "results": [
            {"materialId": "m1", "file": "Slides.pdf", "excerpt": "[p.3] JOIN là gì", "score": 0.9},
            {"materialId": "m2", "file": "join-cte.pptx", "excerpt": "[slide 7] Subquery", "score": 0.8}]})
        return citations.check(answer, turn, frozenset({citations.TIME, citations.PAGE}))

    def test_a_page_the_file_returned_passes_under_any_usual_spelling(self):
        for answer in ("JOIN nối bảng (Slides.pdf, p.3).", "JOIN nối bảng (slides, [p.3]).", "Xem (Slides.pdf, trang 3).",
                       "Subquery (join-cte.pptx, slide 7)."):
            with self.subTest(answer=answer):
                self.assertIsNone(self.check(answer))

    def test_a_page_not_returned_or_of_another_file_is_wrong(self):
        self.assertIsNotNone(self.check("JOIN nối bảng (Slides.pdf, p.9)."))
        self.assertIsNotNone(self.check("JOIN nối bảng (Other.pdf, p.3)."))
        self.assertEqual(self.check("JOIN nối bảng (Slides.pdf, p.9).").fallback, "JOIN nối bảng.")


class UrlCitationTest(unittest.TestCase):
    def check(self, answer):
        from app.agent import citations

        turn = returned("knowledge_search_policy", {"question": "q", "passages": [
            {"title": "Hoàn tiền", "url": "https://cinx.vn/policies/hoan-tien", "text": "7 ngày", "score": 0.9}]})
        return citations.check(answer, turn, frozenset({citations.URL}))

    def test_a_link_the_search_returned_passes(self):
        self.assertIsNone(self.check("Xem [Chính sách hoàn tiền](https://cinx.vn/policies/hoan-tien)."))
        self.assertIsNone(self.check("Xem https://cinx.vn/policies/hoan-tien/."))

    def test_an_invented_link_is_wrong_and_stripping_keeps_the_label(self):
        correction = self.check("Xem [Chính sách hoàn tiền](https://cinx.vn/policies/refund) hoặc https://cinx.vn/x.")
        self.assertIn("https://cinx.vn/policies/hoan-tien", correction.message)
        self.assertEqual(correction.fallback, "Xem Chính sách hoàn tiền hoặc.")


class CitationTurnTest(unittest.IsolatedAsyncioTestCase):
    """A whole tutor turn with a scripted model: a wrong moment is sent back, and stripped once retries run out."""

    async def asyncSetUp(self):
        from app.governance.service import GovernanceService
        from tests.test_learner_tools import FakeLearning

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("u1", 1)
        await support.grant_credits(self.sessions, "u1")
        self.transport = httpx.MockTransport(support.course_access(FakeLearning()))

    async def run_turn(self, answers):
        from app.agent.deps import PageContext
        from app.sessions.chat import ChatRequest, ChatService
        from app.tools.http import ServiceClient

        steps = [("select_capability", {"capability_id": "learner.lesson_tutor"}), ("learning_get_lesson_transcript", {}),
                 *answers]
        model, self.seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=ServiceClient(support.FakeExchanger(), transport=self.transport),
                              model_resolver=lambda tier: model)
        request = ChatRequest(message="hi", placement="lesson_player",
                              context=PageContext(courseId="c1", lessonId="l1", positionMs=6000))
        async with self.sessions() as db:
            prepared = await service.prepare(db, support.user("u1"), request, f"k{id(answers)}")
        return [e async for e in service.stream(support.user("u1"), prepared)]

    async def retry_prompts(self):
        return await support.sent_back_texts(self.sessions)

    async def test_a_wrong_moment_is_sent_back_and_the_corrected_answer_kept(self):
        events = await self.run_turn(["Ở [04:00] bài nói biến lưu giá trị.", "Ở [00:05] bài nói biến lưu giá trị."])
        self.assertEqual(events[-1]["data"]["answer"], "Ở [00:05] bài nói biến lưu giá trị.")
        self.assertIn("[04:00]", (await self.retry_prompts())[0])

    async def test_on_the_last_retry_the_wrong_moment_is_stripped_instead_of_failing_the_turn(self):
        events = await self.run_turn(["Ở [04:00] bài nói a.", "Ở [04:10] bài nói a.", "Ở [04:20] bài nói a, [00:05] nói b."])
        self.assertEqual(events[-1]["event"], "done")
        self.assertEqual(events[-1]["data"]["answer"], "Ở bài nói a, [00:05] nói b.")
        self.assertEqual(len((await self.retry_prompts())), 2)


if __name__ == "__main__":
    unittest.main()
