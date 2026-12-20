import unittest

from tests import support
from tests.test_chat import ChatTestBase


LONG = " ".join(["chữ"] * 120) + " Bạn thử nghĩ xem?"


class ModeRulesTest(unittest.TestCase):
    def test_an_answer_within_the_rules_passes(self):
        from app.agent.modes import TutorMode, check

        self.assertIsNone(check("Ở [02:10] bài nói range dừng trước 5. Bạn thử đoán số cuối là gì?", TutorMode.GIVE_HINT, 0))

    # TC-AIR-02-03
    def test_a_hint_over_its_length_is_sent_back_and_kept_after_the_last_retry(self):
        from app.agent.modes import TutorMode, check

        correction = check(LONG, TutorMode.GIVE_HINT, 0)
        self.assertIn("under 90", correction.message)
        self.assertEqual(correction.fallback, LONG)

    def test_an_answer_must_end_with_exactly_one_question(self):
        from app.agent.modes import TutorMode, check

        self.assertIn("(it has 0)", check("range(5) cho các số 0 đến 4.", TutorMode.EXPLAIN, 0).message)
        self.assertIn("(it has 2)", check("Bạn hiểu chưa? Thử lại nhé?", TutorMode.EXPLAIN, 0).message)

    def test_a_question_mark_inside_code_is_not_a_question(self):
        from app.agent.modes import TutorMode, check

        answer = "Xem `x if x else y?` và\n```js\nconst a = b ? 1 : 2\n```\nBạn thấy khác gì?"
        self.assertIsNone(check(answer, TutorMode.EXPLAIN, 0))

    # TC-AI-02-03
    def test_the_summing_up_turn_asks_nothing_new(self):
        from app.agent.modes import CHECK_QUESTIONS, TutorMode, check

        self.assertIsNotNone(check("Đúng rồi. Câu tiếp: break làm gì?", TutorMode.CHECK_UNDERSTANDING, CHECK_QUESTIONS))
        self.assertIsNone(check("Đúng rồi. Bạn nắm vững range, xem lại [03:00].", TutorMode.CHECK_UNDERSTANDING,
                                CHECK_QUESTIONS))

    def test_the_round_counts_the_check_turns_just_before(self):
        from app.agent.modes import step_of

        check = "CHECK_UNDERSTANDING"
        self.assertEqual(step_of([]), 0)
        self.assertEqual(step_of([check, check, "EXPLAIN", check]), 2)
        self.assertEqual(step_of([None, check]), 0)
        # after the summing-up turn a new round starts
        self.assertEqual(step_of([check] * 4), 0)

    def test_each_step_of_a_round_says_what_to_do(self):
        from app.agent.modes import TutorMode, instructions

        self.assertIn("first of 3", instructions(TutorMode.CHECK_UNDERSTANDING, 0))
        self.assertIn("question 2 of 3", instructions(TutorMode.CHECK_UNDERSTANDING, 1))
        self.assertIn("Ask no new question", instructions(TutorMode.CHECK_UNDERSTANDING, 3))


class ChatModeTest(ChatTestBase):
    async def mode_turn(self, service, mode, message="Gợi ý giúp mình", key="k1", session_id=None, placement="lesson_player"):
        from app.sessions.chat import ChatRequest

        request = ChatRequest(message=message, placement=placement, mode=mode, sessionId=session_id,
                              context={"courseId": "c1", "lessonId": "c1-l1"})
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.learner, request, key)
        return prepared, [event async for event in service.stream(self.learner, prepared)]

    # TC-AI-02-02
    async def test_a_mode_belongs_to_the_lesson_player_only(self):
        from app.core.problem import ProblemDetailException

        with self.assertRaises(ProblemDetailException) as raised:
            await self.mode_turn(self.service([]), "EXPLAIN", placement="home")
        self.assertEqual((raised.exception.status, raised.exception.code), (400, "MODE_NOT_ALLOWED"))

    # TC-AI-02-01
    async def test_a_mode_pins_the_tutor_and_gives_the_model_its_rules(self):
        from app.sessions.entities import AgentTurn

        prepared, events = await self.mode_turn(self.service([("learning_get_lesson_transcript", {}), "Bạn thử xem range dừng ở đâu?"]), "GIVE_HINT")
        self.assertEqual(events[-1]["event"], "done")
        self.assertEqual(events[-1]["data"]["capabilityId"], "learner.lesson_tutor")
        prompt = str(self.seen[0])
        self.assertIn("Mode the learner chose: GIVE_HINT", prompt)
        self.assertNotIn("select_capability", prompt)
        async with self.sessions() as db:
            turn = await db.get(AgentTurn, prepared.turn_id)
        self.assertEqual((turn.mode, turn.context["lessonId"]), ("GIVE_HINT", "c1-l1"))

    async def test_an_answer_breaking_the_mode_is_rewritten(self):
        _, events = await self.mode_turn(self.service([("learning_get_lesson_transcript", {}), LONG, "Bạn thử xem range dừng ở đâu?"]), "GIVE_HINT")
        self.assertEqual(events[-1]["data"]["answer"], "Bạn thử xem range dừng ở đâu?")

    async def test_the_same_key_with_another_mode_is_refused(self):
        from app.core.problem import ProblemDetailException

        prepared, _ = await self.mode_turn(self.service([("learning_get_lesson_transcript", {}), "Bạn thử xem range dừng ở đâu?"]), "GIVE_HINT")
        with self.assertRaises(ProblemDetailException) as raised:
            await self.mode_turn(self.service([]), "EXPLAIN", session_id=prepared.session_id)
        self.assertEqual(raised.exception.code, "IDEMPOTENCY_KEY_REUSED")

    async def test_a_mode_reads_the_lesson_before_it_answers(self):
        # an answer from memory is sent back until the lesson has been read; no "same reply again" way out
        steps = ["range(5) cho 0 đến 4.", ("learning_get_lesson_transcript", {}), "Bạn thử xem range dừng ở đâu?"]
        _, events = await self.mode_turn(self.service(steps), "GIVE_HINT")
        self.assertEqual(events[-1]["data"]["answer"], "Bạn thử xem range dừng ở đâu?")
        self.assertIn("learning_get_lesson_transcript", str(self.seen[1]))

    async def test_a_model_that_never_reads_the_lesson_still_answers(self):
        # found on gemma4:12b with thinking off: three answers in a row without the tool ended the turn in an error
        answer = "range dừng trước số bạn đưa vào. Bạn thử đoán xem?"
        _, events = await self.mode_turn(self.service([answer, answer, answer]), "GIVE_HINT")
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", answer))

    async def test_an_answer_from_memory_on_a_lesson_page_gets_a_second_look(self):
        # no mode: the model answered without loading any capability; it is sent back once and then goes through the tutor
        steps = ["range(3) ra 0, 1, 2.", ("select_capability", {"capability_id": "learner.lesson_tutor"}),
                 ("learning_get_lesson_transcript", {}), "Bạn thử đoán xem range(3) dừng ở số nào?"]
        _, events = await self.mode_turn(self.service(steps), None, message="range(3) ra những số nào?")
        self.assertEqual(events[-1]["data"]["capabilityId"], "learner.lesson_tutor")
        self.assertIn("do not answer from memory", str(self.seen[1]))

    async def test_small_talk_on_a_lesson_page_is_taken_when_repeated(self):
        _, events = await self.mode_turn(self.service(["Chào bạn!", "Chào bạn!"]), None, message="hi")
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", "Chào bạn!"))
        self.assertEqual(len(self.seen), 2)

    async def test_a_check_round_knows_how_many_questions_came_before(self):
        prepared, _ = await self.mode_turn(self.service([("learning_get_lesson_transcript", {}), "Câu 1: range(5) có số 5 không?"]), "CHECK_UNDERSTANDING")
        _, _ = await self.mode_turn(self.service(["Đúng. Câu 2: break làm gì?"]), "CHECK_UNDERSTANDING", message="Không",
                                    key="k2", session_id=prepared.session_id)
        third, _ = await self.mode_turn(self.service(["Đúng. Câu 3: continue làm gì?"]), "CHECK_UNDERSTANDING",
                                        message="Dừng vòng lặp", key="k3", session_id=prepared.session_id)
        self.assertEqual(third.mode_step, 2)
        self.assertIn("question 3 of 3", str(self.seen[0]))


if __name__ == "__main__":
    unittest.main()
