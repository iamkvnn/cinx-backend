import json
import unittest
from types import SimpleNamespace

import httpx

from tests import support


def ok(data):
    return httpx.Response(200, json={"success": True, "data": data})


def refuse(status, code):
    return httpx.Response(status, json={"success": False, "error": {"code": code}})


class Learning:
    """A course with one chapter; quizzes maps a lesson id to its stored questions."""

    def __init__(self, lessons=None, quizzes=None, status="DRAFT", fail_quiz=0):
        self.lessons = [{"id": "q1", "title": "Check 1", "lessonType": "QUIZ"},
                        {"id": "v1", "title": "Intro", "lessonType": "VIDEO"}] if lessons is None else lessons
        self.quizzes = {} if quizzes is None else quizzes
        self.status, self.fail_quiz, self.posts, self.keys = status, fail_quiz, [], {}

    def __call__(self, request):
        path, post = request.url.path, request.method == "POST"
        if post:
            body = json.loads(request.content)
            self.posts.append((path, body))
        if path.endswith("/draft/curriculum"):
            return ok({"sections": [{"id": "s1", "title": "One", "lessons": self.lessons}]})
        if path.endswith("/draft"):
            return ok({"publishStatus": self.status})
        if path.endswith("/sections/s1/lessons"):
            key = request.headers.get("Idempotency-Key")
            if key not in self.keys:
                self.keys[key] = f"n{len(self.keys) + 1}"
                self.lessons.append({"id": self.keys[key], "title": body["title"], "lessonType": "QUIZ"})
            return ok({"id": self.keys[key]})
        lesson = path.split("/lessons/")[1].split("/")[0]
        if path.endswith("/quizzes/questions"):
            if post:
                self.quizzes[lesson].append(body)
                return ok({"id": "x"})
            return ok(self.quizzes[lesson]) if lesson in self.quizzes else refuse(404, "RESOURCE_NOT_FOUND")
        if path.endswith("/quizzes") and post:
            if self.fail_quiz:
                self.fail_quiz -= 1
                return refuse(400, "VALIDATION_FAILED")
            if lesson in self.quizzes:
                return refuse(409, "RESOURCE_ALREADY_EXISTS")
            self.quizzes[lesson] = list(body["questions"])
            return ok(None)
        return refuse(404, "RESOURCE_NOT_FOUND")


class Proposals:
    def __init__(self):
        self.calls = []

    async def __call__(self, type_id, payload):
        self.calls.append((type_id, payload))
        return {"status": "PENDING_APPROVAL"}


def client(learning):
    from app.tools.http import ServiceClient

    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(learning))


def ctx(learning, lesson_id=None):
    from app.agent.deps import PageContext

    proposals = Proposals()
    deps = SimpleNamespace(user=support.user("i1"), propose=proposals, client=client(learning),
                           context=PageContext(courseId="c1", lessonId=lesson_id))
    return SimpleNamespace(deps=deps), proposals


def question(text="What is a join?", kind="SINGLE_CHOICE", options=None):
    from app.capabilities.instructor.quiz_author import QuizQuestion

    options = options or [{"optionText": "a", "isCorrect": True}, {"optionText": "b", "isCorrect": False}]
    return QuizQuestion(questionText=text, questionType=kind, options=options)


def payload(*questions, **target):
    from app.capabilities.instructor.quiz_author import QuizWrite

    target = target or {"lessonId": "q1"}
    return QuizWrite(courseId="c1", questions=list(questions), **target)


NEW = {"sectionId": "s1", "lessonTitle": "Joins"}


async def write(learning, body, key="k"):
    from app.actions.types import action_types

    return await action_types.get("quiz.write").execute(body, key, "token", client(learning))


class AnswerKeyTest(unittest.TestCase):
    def test_a_wrong_key_is_refused_per_type(self):
        from pydantic import ValidationError

        both = [{"optionText": "a", "isCorrect": True}, {"optionText": "b", "isCorrect": True}]
        none = [{"optionText": "a", "isCorrect": False}, {"optionText": "b", "isCorrect": False}]
        bad = [("SINGLE_CHOICE", both), ("MULTI_CHOICE", none), ("SINGLE_CHOICE", [{"optionText": "a"}]),
               ("ORDERING", [{"optionText": "a"}]), ("SHORT_TEXT", [{"optionText": "  "}]),
               ("MATCHING", [{"optionText": "a", "matchText": "1"}, {"optionText": "b"}]),
               ("MATCHING", [{"optionText": "a", "matchText": "1"}, {"optionText": "b", "matchText": "1"}]),
               ("ESSAY", both)]
        for kind, options in bad:
            with self.subTest(kind=kind, options=options), self.assertRaises(ValidationError):
                question(kind=kind, options=options)

    def test_order_follows_the_list_and_every_row_of_an_ordering_counts(self):
        got = question(kind="ORDERING", options=[{"optionText": "a", "isCorrect": False, "optionOrder": 9},
                                                 {"optionText": "b", "matchText": "x"}])
        self.assertEqual([(o.optionOrder, o.isCorrect, o.matchText) for o in got.options],
                         [(1, True, None), (2, True, None)])
        self.assertTrue(got.aiAssisted)
        self.assertEqual(len(question(kind="SHORT_TEXT", options=[{"optionText": "SQL"}]).options), 1)

    def test_a_new_lesson_needs_a_chapter_and_a_title(self):
        from pydantic import ValidationError

        with self.assertRaises(ValidationError):
            payload(question(), sectionId="s1")


class ProposeTest(unittest.IsolatedAsyncioTestCase):
    async def test_the_quiz_on_screen_is_the_target(self):
        from app.capabilities.instructor.quiz_author import quiz_propose

        context, proposals = ctx(Learning(), lesson_id="q1")
        await quiz_propose(context, [question()])

        type_id, body = proposals.calls[0]
        self.assertEqual((type_id, body["lessonId"], body["lessonTitle"]), ("quiz.write", "q1", "Check 1"))

    async def test_a_chapter_gives_a_new_quiz_lesson_and_nothing_is_written(self):
        from app.capabilities.instructor.quiz_author import quiz_propose

        learning = Learning()
        context, proposals = ctx(learning, lesson_id="q1")
        await quiz_propose(context, [question()], section_id="s1", lesson_title="Joins")

        self.assertEqual((proposals.calls[0][1]["lessonId"], proposals.calls[0][1]["sectionId"]), (None, "s1"))
        self.assertEqual(learning.posts, [])

    async def test_no_target_a_video_lesson_or_a_repeat_is_sent_back(self):
        from pydantic_ai import ModelRetry

        from app.capabilities.instructor.quiz_author import quiz_propose

        stored = question().model_dump(mode="json")
        context, proposals = ctx(Learning(quizzes={"q1": [stored]}), lesson_id="v1")
        for target in ({}, {"lesson_id": "v1"}, {"lesson_id": "q1"}):
            with self.subTest(target=target), self.assertRaises(ModelRetry):
                await quiz_propose(context, [question()], **target)
        self.assertEqual(proposals.calls, [])

    async def test_a_course_under_review_gets_no_card(self):
        from app.capabilities.instructor.quiz_author import quiz_propose

        context, proposals = ctx(Learning(status="WAITING_APPROVAL"), lesson_id="q1")
        result = await quiz_propose(context, [question()])

        self.assertIn("COURSE_WAITING_APPROVAL", result["error"])
        self.assertEqual(proposals.calls, [])


class WriteTest(unittest.IsolatedAsyncioTestCase):
    async def test_an_empty_quiz_lesson_is_created_with_its_questions_once(self):
        learning = Learning()
        body = payload(question("A?"), question("B?"))
        first = await write(learning, body)
        second = await write(learning, body)

        self.assertEqual((first["added"], second["added"], second["skipped"]), (2, 0, 2))
        self.assertEqual(len(learning.quizzes["q1"]), 2)
        self.assertEqual(learning.posts[0][1]["numberOfQuestionPerQuizSession"], 2)

    async def test_a_quiz_that_exists_gets_only_the_missing_questions(self):
        learning = Learning(quizzes={"q1": [question("A?").model_dump(mode="json")]})
        result = await write(learning, payload(question("A?"), question("B?")))

        self.assertEqual((result["added"], result["skipped"]), (1, 1))
        self.assertEqual([p for p, _ in learning.posts], ["/api/v1/courses/c1/lessons/q1/quizzes/questions"])

    async def test_a_new_lesson_is_not_made_twice_after_a_partial_failure(self):
        from app.tools.http import ToolHttpError

        learning = Learning(fail_quiz=1)
        body = payload(question(), **NEW)
        with self.assertRaises(ToolHttpError):
            await write(learning, body, "first")
        # asked again: a new proposal, so a new key
        result = await write(learning, body, "second")
        again = await write(learning, body, "third")

        self.assertEqual([l["title"] for l in learning.lessons].count("Joins"), 1)
        self.assertEqual((result["lessonId"], result["added"], again["added"]), ("n1", 1, 0))

    async def test_another_quiz_with_the_same_title_is_left_alone(self):
        other = question("Other?").model_dump(mode="json")
        learning = Learning(lessons=[{"id": "q9", "title": "Joins", "lessonType": "QUIZ"}], quizzes={"q9": [other]})
        result = await write(learning, payload(question(), **NEW))

        self.assertTrue(result["createdLesson"])
        self.assertEqual(learning.quizzes["q9"], [other])


class RoutingTest(unittest.TestCase):
    def test_the_course_editor_offers_it_and_the_switch_hides_it(self):
        from app.agent.persona import Placement
        from app.agent.registry import Persona, registry

        def offered(disabled=frozenset()):
            permissions = frozenset({"assistant.agent.use.instructor"})
            return {c.id for c in registry.available(Persona.INSTRUCTOR, Placement.INSTRUCTOR_COURSE.value,
                                                     permissions, disabled)}

        self.assertIn("instructor.quiz_author", offered())
        self.assertNotIn("instructor.quiz_author", offered(frozenset({"instructor.quiz_author"})))


if __name__ == "__main__":
    unittest.main()
