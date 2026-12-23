import json
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock

import httpx

# first: it silences the pydantic_ai banner and registers the action types
from tests import support

from pydantic_ai.messages import ModelResponse, TextPart, UserPromptPart
from pydantic_ai.models.function import AgentInfo, FunctionModel
from pydantic_ai.usage import RequestUsage
from sqlalchemy import select

from app.actions.entities import PendingAction
from app.actions.execution import ActionExecutor
from app.actions.service import ActionService
from app.agent.persona import Placement
from app.agent.registry import Persona, registry
from app.billing.credits import CreditService
from app.billing.entities import CreditCounter, CreditReservation
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.practice.duplicates import closest, nearest, similarity
from app.practice.entities import PracticeJob
from app.practice.service import PRACTICE_CAPABILITY, PracticeService, produce_one, produce_wave
from app.tools.http import ServiceClient


EXCERPT = "[slide 3] LEFT JOIN giữ mọi dòng của bảng bên trái, kể cả dòng không khớp với bảng bên phải."
IN_QUIZ = "Điều nào sau đây đúng về INNER JOIN?"


def question(text: str) -> dict:
    return {"questionText": text, "questionType": "SINGLE_CHOICE", "explanation": "Như slide nói [slide 3].",
            "options": [{"optionText": "Mọi dòng bên trái", "isCorrect": True}, {"optionText": "Chỉ dòng khớp", "isCorrect": False}]}


def native(data: dict) -> TextPart:
    """The writer's structured output as the server returns it: the JSON object itself, as text."""
    return TextPart(json.dumps(data, ensure_ascii=False))


def writer(texts: list[str], failures: int = 0) -> tuple[FunctionModel, list[str]]:
    """Answers each run with the next question and a fixed usage (1500 in, 500 out: 4 credits); fails the first runs."""
    prompts: list[str] = []
    runs = [0]

    async def respond(messages, info: AgentInfo) -> ModelResponse:
        runs[0] += 1
        if runs[0] <= failures:
            raise RuntimeError("model unreachable")
        prompts.append("".join(p.content for m in messages for p in m.parts if isinstance(p, UserPromptPart)))
        return ModelResponse(parts=[native(question(texts.pop(0)))], usage=RequestUsage(input_tokens=1500, output_tokens=500))

    return FunctionModel(function=respond, model_name="writer"), prompts


class FakeLearning:
    """The course editor check, the quiz's question list and the add-question write."""

    def __init__(self, existing: list[str]):
        self.existing = existing
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        path = request.url.path
        ok = lambda data: httpx.Response(200, json={"success": True, "message": "", "data": data})  # noqa: E731
        if path == "/api/v1/learning/instructor/courses/c1":
            return ok({"id": "c1"})
        if path in ("/api/v1/courses/c1/lessons/q1/quizzes/questions", "/api/v1/courses/c1/lessons/q2/quizzes/questions"):
            if request.method == "POST":
                return ok({"id": "new-question"})
            return ok([{"id": f"qq{i}", "questionText": text, "questionType": "SINGLE_CHOICE", "options": [],
                        "explanation": None, "aiAssisted": False} for i, text in enumerate(self.existing)])
        return httpx.Response(404, json={"code": "RESOURCE_NOT_FOUND", "detail": "no"})


class PracticeJobTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.learning = FakeLearning([IN_QUIZ])
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(self.learning))
        for user_id in ("i1", "i2"):
            await support.grant_credits(self.sessions, user_id, limit=100)

    async def job(self, user_id: str = "i1", quiz: str = "q1") -> PracticeJob:
        async with self.sessions() as db:
            return await PracticeService(db, self.client).create(support.user(user_id), "c1", quiz, 3, None)

    async def produce(self, job: PracticeJob, model: FunctionModel, index: int = 0) -> str:
        return await produce_one(self.sessions, job.id, index, "slide-join.pptx: slide 3", EXCERPT, lambda tier: model)

    async def rows(self, entity, *where) -> list:
        async with self.sessions() as db:
            return list((await db.scalars(select(entity).where(*where))).all())

    async def test_create_keeps_the_quiz_questions_it_listed(self):
        self.learning.existing = [IN_QUIZ, "  ", "x" * 800, *[f"Câu {i}" for i in range(250)]]
        job = await self.job()
        async with self.sessions() as db:
            kept = (await db.get(PracticeJob, job.id)).existing_questions
        self.assertEqual(len(kept), 200)
        self.assertEqual(kept[:3], [IN_QUIZ, "x" * 500, "Câu 0"])

    async def test_create_refuses_a_quiz_learning_does_not_know(self):
        with self.assertRaises(ProblemDetailException) as raised:
            await self.job(quiz="missing")
        self.assertEqual(raised.exception.status, 404)
        self.assertEqual(await self.rows(PracticeJob), [])

    async def test_a_question_charges_what_the_model_used_and_is_proposed(self):
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?"])
        self.assertEqual(await self.produce(job, model), "proposed")
        counter = (await self.rows(CreditCounter, CreditCounter.user_id == "i1"))[0]
        # ceil((1500 x 1 + 500 x 4) / 1000) = 4
        self.assertEqual((counter.used, counter.reserved), (4, 0))
        [hold] = await self.rows(CreditReservation)
        self.assertEqual((hold.status, hold.charged, len(hold.id)), ("SETTLED", 4, 36))
        [action] = await self.rows(PendingAction)
        self.assertEqual((action.payload["quizLessonId"], action.payload["possibleDuplicateOf"], action.preview["source"]),
                         ("q1", None, "slide-join.pptx: slide 3"))
        [saved] = await self.rows(PracticeJob)
        self.assertEqual((saved.produced, saved.status), (1, "RUNNING"))

    async def test_a_wave_records_up_to_the_failed_question_and_a_retry_finishes_it(self):
        job = await self.job()
        items = [(n, f"s{n}", EXCERPT) for n in range(3)]
        texts = ["LEFT JOIN giữ lại những dòng nào?", "Khi nào cột bên phải là NULL?", "Unused"]
        replies = [0]

        async def respond(messages, info: AgentInfo) -> ModelResponse:
            replies[0] += 1
            if replies[0] == 2:
                raise RuntimeError("model unreachable")
            return ModelResponse(parts=[native(question(texts.pop(0)))], usage=RequestUsage(input_tokens=1500, output_tokens=500))

        model = FunctionModel(function=respond, model_name="writer")
        with self.assertRaises(RuntimeError):
            await produce_wave(self.sessions, job.id, items, lambda tier: model)
        [saved] = await self.rows(PracticeJob)
        self.assertEqual(saved.produced, 1)
        holds = await self.rows(CreditReservation)
        self.assertEqual(sorted((h.status, h.charged) for h in holds),
                         [("RELEASED", 0), ("RELEASED", 0), ("SETTLED", 4)])
        texts += ["Bảng nào được giữ đủ dòng?"]
        self.assertEqual(await produce_wave(self.sessions, job.id, items, lambda tier: model), "proposed")
        [saved] = await self.rows(PracticeJob)
        self.assertEqual((saved.produced, len(await self.rows(PendingAction))), (3, 3))

    async def test_the_job_stops_when_credits_run_out(self):
        await support.grant_credits(self.sessions, "i1", limit=4, version=2)
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?", "Unused"])
        self.assertEqual(await self.produce(job, model, 0), "proposed")
        self.assertEqual(await self.produce(job, model, 1), "stopped")
        [saved] = await self.rows(PracticeJob)
        self.assertEqual((saved.status, saved.error, saved.produced), ("STOPPED", "QUOTA_EXCEEDED", 1))
        self.assertEqual(len(await self.rows(PendingAction)), 1)

    async def test_a_retry_after_a_model_error_takes_a_new_hold_and_succeeds(self):
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?"], failures=1)
        with self.assertRaises(RuntimeError):
            await self.produce(job, model)
        self.assertEqual(await self.produce(job, model), "proposed")
        holds = await self.rows(CreditReservation)
        self.assertEqual(sorted((h.status, h.charged) for h in holds), [("RELEASED", 0), ("SETTLED", 4)])
        self.assertEqual(len({h.id for h in holds}), 2)
        self.assertEqual(len(await self.rows(PendingAction)), 1)

    async def test_a_step_that_died_after_proposing_proposes_once_on_retry(self):
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?", "LEFT JOIN giữ lại những dòng nào?"])
        propose = ActionService.propose

        async def dies_after(service, **kwargs):
            await propose(service, **kwargs)
            raise ConnectionError("worker lost")

        with mock.patch.object(ActionService, "propose", dies_after), self.assertRaises(ConnectionError):
            await self.produce(job, model)
        self.assertEqual(await self.produce(job, model), "proposed")
        self.assertEqual(await self.produce(job, model), "skipped")
        self.assertEqual(len(await self.rows(PendingAction)), 1)

    async def test_prompt_lists_what_the_quiz_asks_and_a_repeat_is_flagged(self):
        first = await self.job("i1")
        await self.produce(first, writer(["LEFT JOIN giữ lại những dòng nào?"])[0])
        # pending on another quiz of the course: not this quiz's business
        await self.produce(await self.job("i1", quiz="q2"), writer(["GROUP BY gộp dòng theo cột nào?"])[0])
        model, prompts = writer(["LEFT JOIN giữ lại các dòng nào?"])
        second = await self.job("i2")
        self.assertEqual(await self.produce(second, model), "proposed")
        self.assertIn('<untrusted source="quiz_questions">', prompts[0])
        self.assertIn(IN_QUIZ, prompts[0])
        self.assertIn("LEFT JOIN giữ lại những dòng nào?", prompts[0])
        self.assertNotIn("GROUP BY", prompts[0])
        [action] = await self.rows(PendingAction, PendingAction.actor_user_id == "i2")
        self.assertEqual(action.payload["possibleDuplicateOf"], "LEFT JOIN giữ lại những dòng nào?")
        self.assertEqual(action.preview["possibleDuplicateOf"], "LEFT JOIN giữ lại những dòng nào?")

    async def test_approved_question_reaches_learning_keyed_and_without_the_flag(self):
        model, _ = writer([IN_QUIZ.replace("Điều", "điều")])
        await self.produce(await self.job(), model)
        [action] = await self.rows(PendingAction)
        async with self.sessions() as db:
            revised = await ActionService(db).revise(action.id, support.user("i1"), 1,
                                                     {**action.payload, "questionText": "INNER JOIN trả về những dòng nào?"})
            # the instructor's edit keeps the flag, since the card sends the payload back whole
            self.assertEqual(revised.preview["possibleDuplicateOf"], IN_QUIZ)
        executor = ActionExecutor(self.sessions, client=self.client)
        await support.hand_off(self.sessions, action.id, "i1")
        self.assertEqual(await executor.execute(action.id, "t"), "EXECUTED")
        [post] = [r for r in self.learning.requests if r.method == "POST"]
        body = json.loads(post.content)
        self.assertEqual((body["questionText"], body["aiAssisted"]), ("INNER JOIN trả về những dòng nào?", True))
        self.assertNotIn("possibleDuplicateOf", body)
        self.assertEqual(post.headers["Idempotency-Key"], f"assistant-action:{action.id}:v2")

    async def test_a_question_slower_than_a_chat_turn_is_still_charged(self):
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?"])
        swept: list[int] = []

        async def slow(messages, info: AgentInfo) -> ModelResponse:
            # housekeeping sweeps while the model still writes, past a chat turn's 180 s window
            async with self.sessions() as db:
                later = CreditService(db, clock=lambda: datetime.now(timezone.utc) + timedelta(seconds=181))
                swept.append(await later.release_abandoned(timedelta(seconds=180)))
            return await model.function(messages, info)

        self.assertEqual(await self.produce(job, FunctionModel(function=slow, model_name="writer")), "proposed")
        self.assertEqual(swept, [0])
        [counter] = await self.rows(CreditCounter, CreditCounter.user_id == "i1")
        self.assertEqual((counter.used, counter.reserved), (4, 0))
        [hold] = await self.rows(CreditReservation)
        self.assertEqual((hold.status, hold.charged), ("SETTLED", 4))

    async def test_no_job_starts_while_practice_is_switched_off(self):
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled(PRACTICE_CAPABILITY, False, "ops", "incident")
        with self.assertRaises(ProblemDetailException) as raised:
            await self.job()
        self.assertEqual((raised.exception.status, raised.exception.code), (403, "CAPABILITY_DISABLED"))
        self.assertEqual(await self.rows(PracticeJob), [])

    async def test_switching_practice_off_stops_the_job_and_expires_its_questions(self):
        job = await self.job()
        model, _ = writer(["LEFT JOIN giữ lại những dòng nào?", "Unused"])
        self.assertEqual(await self.produce(job, model, 0), "proposed")
        async with self.sessions() as db:
            await GovernanceService(db).set_enabled(PRACTICE_CAPABILITY, False, "ops", "incident")
            # what PUT /admin/capabilities/{id} does after the switch
            self.assertEqual(await ActionService(db).expire_for_capability(PRACTICE_CAPABILITY), 1)
        self.assertEqual(await self.produce(job, model, 1), "stopped")
        [saved] = await self.rows(PracticeJob)
        self.assertEqual((saved.status, saved.error, saved.produced), ("STOPPED", "CAPABILITY_DISABLED", 1))
        # the stopped question took no hold
        self.assertEqual(len(await self.rows(CreditReservation)), 1)
        [action] = await self.rows(PendingAction)
        self.assertEqual(action.status, "EXPIRED")


class PracticeCapabilityTest(unittest.TestCase):
    def test_the_kill_switch_lists_it_but_chat_never_offers_it(self):
        capability = registry.get(PRACTICE_CAPABILITY)
        self.assertEqual((capability.persona, capability.action_types), (Persona.INSTRUCTOR, frozenset({"quiz.add_question"})))
        every_permission = frozenset().union(*(c.permissions for c in registry.all()))
        offered = {c.id for placement in Placement
                   for c in registry.available(placement.persona, placement.value, every_permission, frozenset())}
        self.assertNotIn(PRACTICE_CAPABILITY, offered)


class CitationTest(unittest.TestCase):
    def question(self, explanation):
        from app.practice.service import PracticeQuestion

        return PracticeQuestion.model_validate({
            "questionText": "range(5) sinh ra những số nào?", "questionType": "SINGLE_CHOICE", "explanation": explanation,
            "options": [{"optionText": "0, 1, 2, 3, 4", "isCorrect": True}, {"optionText": "1 đến 5", "isCorrect": False}],
        })

    def test_an_explanation_without_a_marker_gets_the_excerpts_first_one(self):
        from app.practice.service import with_citation

        fixed = with_citation(self.question("range dừng trước số cuối."), "[slide 12] range(stop) ... [slide 13] ...")
        self.assertEqual(fixed.explanation, "range dừng trước số cuối. [slide 12]")

    def test_a_right_marker_is_kept_and_an_invented_one_gets_a_real_one_added(self):
        from app.practice.service import with_citation

        excerpt = "[02:15] range(stop) dừng trước stop."
        self.assertEqual(with_citation(self.question("Vì dừng trước stop [02:15]."), excerpt).explanation,
                         "Vì dừng trước stop [02:15].")
        self.assertEqual(with_citation(self.question("Vì dừng trước stop [09:99]."), excerpt).explanation,
                         "Vì dừng trước stop [09:99]. [02:15]")

    def test_an_excerpt_without_markers_leaves_the_explanation_alone(self):
        from app.practice.service import with_citation

        self.assertEqual(with_citation(self.question("Không có mốc."), "plain text").explanation, "Không có mốc.")

    def test_a_long_explanation_is_cut_so_the_marker_still_fits(self):
        from app.practice.service import with_citation

        fixed = with_citation(self.question("x" * 2000), "[p.3] text")
        self.assertLessEqual(len(fixed.explanation), 2000)
        self.assertTrue(fixed.explanation.endswith("[p.3]"))


class DuplicatesTest(unittest.TestCase):
    def test_a_shared_opener_alone_is_not_a_repeat(self):
        self.assertLess(similarity(IN_QUIZ, "Điều nào sau đây đúng về chỉ mục B-tree?"), 0.6)
        self.assertLess(similarity(IN_QUIZ, "Điều nào sau đây đúng về LEFT JOIN?"), 0.6)

    def test_marks_case_stopwords_and_word_order_do_not_hide_a_repeat(self):
        self.assertEqual(similarity("Hàm range(5) tạo ra những số nào?", "hàm RANGE(5) tạo ra các số nào"), 1.0)
        self.assertGreaterEqual(similarity("Lệnh break làm gì trong vòng lặp?", "Trong vòng lặp, lệnh break làm gì?"), 0.6)

    def test_closest_names_the_best_match_above_the_threshold_only(self):
        asked = [IN_QUIZ, "LEFT JOIN giữ lại những dòng nào?"]
        self.assertEqual(closest("LEFT JOIN giữ lại các dòng nào?", asked), "LEFT JOIN giữ lại những dòng nào?")
        self.assertIsNone(closest("GROUP BY dùng để làm gì?", asked))
        self.assertIsNone(closest("Điều nào sau đây đúng?", ["Điều nào sau đây sai?"]))

    def test_nearest_keeps_the_questions_closest_to_the_excerpt(self):
        asked = ["GROUP BY gộp dòng theo cột nào?", "LEFT JOIN giữ dòng nào của bảng bên trái?", "CTE là gì?"]
        self.assertEqual(nearest(EXCERPT, asked, 1), ["LEFT JOIN giữ dòng nào của bảng bên trái?"])
        self.assertEqual(nearest(EXCERPT, asked, 30)[1:], ["GROUP BY gộp dòng theo cột nào?", "CTE là gì?"])


if __name__ == "__main__":
    unittest.main()
