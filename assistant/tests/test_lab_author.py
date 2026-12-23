import json
import unittest
import unittest.mock
from types import SimpleNamespace

import httpx
from pydantic_ai import ModelRetry, RunUsage

from tests import support

from app.actions.types import action_types
from app.agent.persona import Placement
from app.agent.registry import registry
from app.capabilities.instructor import lab_author
from app.tools.http import ServiceClient, ToolHttpError


def ok(data):
    return httpx.Response(200, json={"success": True, "data": data})


def lab_draft(**changes):
    return {"lessonId": "lab1", "kind": "ENVIRONMENT", "draftHash": "h1", "updatedAt": "x", "imageId": "ubuntu-node",
            "statement": "Old", "passScore": 8, "tutorEnabled": True, "profile": "STANDARD", "setupScript": "",
            "recipe": {"services": [{"id": "nginx"}], "files": [{"path": "server.js"}]},
            "steps": [{"id": "s1", "title": "t", "body": "b", "checkScript": "c", "solveScript": "s", "hints": []}],
            **changes}


PROPOSAL = {"statement": "New", "recipe": {"services": [{"id": "nginx"}]}, "hints": [], "estimatedMinutes": 20,
            "steps": [{"id": None, "title": "t2", "body": "b", "checkScript": "c", "solveScript": "s", "hints": []}]}


class Learning:
    def __init__(self, lessons=None, labs=None):
        self.lessons = [{"id": "lab1", "title": "Nginx", "lessonType": "LAB"},
                        {"id": "v1", "title": "Intro", "lessonType": "VIDEO"}] if lessons is None else lessons
        self.labs = {} if labs is None else labs
        self.writes = []

    def __call__(self, request):
        path, method = request.url.path, request.method
        if method != "GET":
            self.writes.append((method, path, json.loads(request.content), request.headers.get("If-Match"),
                                dict(request.url.params)))
        if path.endswith("/draft/curriculum") or path.endswith("/curriculum"):
            return ok({"sections": [{"id": "s1", "title": "One", "lessons": self.lessons}]})
        if path.endswith("/draft"):
            return ok({"publishStatus": "DRAFT"})
        if path.endswith("/sections/s1/lessons"):
            self.lessons.append({"id": "n1", "title": json.loads(request.content)["title"], "lessonType": "LAB"})
            return ok({"id": "n1"})
        lesson = path.split("/lessons/")[1].split("/")[0]
        if method == "POST":
            self.labs[lesson] = {"kind": "ENVIRONMENT", "draftHash": "h0", "statement": "", "recipe": None, "steps": []}
            return ok({"draft": self.labs[lesson]})
        if method == "PUT":
            self.labs[lesson] = json.loads(request.content)
            return ok({"draft": self.labs[lesson]})
        return ok({"draft": self.labs[lesson]}) if lesson in self.labs else httpx.Response(
            404, json={"code": "RESOURCE_NOT_FOUND"})


def client(learning):
    return ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(learning))


class ProposeTest(unittest.IsolatedAsyncioTestCase):
    def context(self, learning, lesson_on_screen="lab1"):
        self.calls = []

        async def propose(type_id, payload):
            self.calls.append((type_id, payload))
            return {"status": "PENDING_APPROVAL"}

        deps = SimpleNamespace(client=client(learning), user=support.user("i1", frozenset()), propose=propose,
                               lab_proposed=False,
                               context=SimpleNamespace(courseId="c1", lessonId=lesson_on_screen))
        return SimpleNamespace(deps=deps, model=None, usage=RunUsage())

    async def propose(self, learning, written=PROPOSAL, **kwargs):
        seen = {}

        async def write(*args, **options):
            seen.update(options)
            return dict(written), []

        async def nothing(*args):
            return []

        with unittest.mock.patch.object(lab_author, "write_draft", write), \
                unittest.mock.patch.object(lab_author, "_passages", nothing):
            result = await lab_author.lab_propose(self.context(learning), "ENVIRONMENT", "nginx", **kwargs)
        return result, seen

    async def test_the_lesson_on_screen_is_never_taken_without_being_named(self):
        with self.assertRaises(ModelRetry):
            await self.propose(Learning(labs={"lab1": lab_draft()}))
        self.assertEqual([], self.calls)

    async def test_a_named_lab_is_rewritten_with_its_own_machine_and_the_card_says_so(self):
        await self.propose(Learning(labs={"lab1": lab_draft()}), lesson_id="lab1")
        payload = self.calls[0][1]
        self.assertEqual(("lab1", "ubuntu-node", "h1", True),
                         (payload["lessonId"], payload["imageId"], payload["base"], payload["replaces"]))

    async def test_a_fix_sends_the_saved_lab_and_keeps_parts_the_writer_dropped(self):
        _, seen = await self.propose(Learning(labs={"lab1": lab_draft()}), lesson_id="lab1", check_errors="502")
        self.assertEqual("502", seen["fix"]["errors"])
        self.assertNotIn("draftHash", seen["fix"]["draft"])
        self.assertEqual([{"path": "server.js"}], self.calls[0][1]["proposal"]["recipe"]["files"])

    async def test_one_message_makes_one_card(self):
        context = self.context(Learning())
        context.deps.lab_proposed = True
        result = await lab_author.lab_propose(context, "CODE", "sum")
        self.assertIn("error", result)
        self.assertEqual([], self.calls)

    async def test_a_lab_never_changes_kind(self):
        result, _ = await self.propose(Learning(labs={"lab1": lab_draft(kind="CODE")}), lesson_id="lab1")
        self.assertIn("error", result)
        self.assertEqual([], self.calls)


class WriteTest(unittest.IsolatedAsyncioTestCase):
    def payload(self, **changes):
        return lab_author.LabWrite(**{"courseId": "c1", "lessonId": "lab1", "kind": "ENVIRONMENT",
                                      "imageId": "ubuntu-node", "proposal": PROPOSAL, "base": "h1", **changes})

    async def write(self, learning, **changes):
        return await lab_author._write(self.payload(**changes), "key", "token", client(learning))

    async def test_saving_keeps_the_settings_and_starts_no_check(self):
        learning = Learning(labs={"lab1": lab_draft()})
        await self.write(learning)
        method, _, body, if_match, params = learning.writes[-1]
        self.assertEqual(("PUT", "h1", {"check": "false"}), (method, if_match, params))
        self.assertEqual(("New", 8, True), (body["statement"], body["passScore"], body["tutorEnabled"]))
        self.assertNotIn("draftHash", body)
        self.assertTrue(body["steps"][0]["id"])

    async def test_a_fix_that_keeps_the_statement_is_still_saved(self):
        learning = Learning(labs={"lab1": lab_draft(statement="New")})
        await self.write(learning)
        self.assertEqual("PUT", learning.writes[-1][0])

    async def test_a_second_approval_finds_its_own_write_and_adds_nothing(self):
        applied = lab_author.merged(lab_draft(), "ENVIRONMENT", PROPOSAL, None)
        learning = Learning(labs={"lab1": {**applied, "draftHash": "h2"}})
        await self.write(learning)
        self.assertEqual([], learning.writes)

    async def test_a_lab_edited_since_the_card_is_not_overwritten(self):
        learning = Learning(labs={"lab1": lab_draft(draftHash="h2")})
        with self.assertRaises(ToolHttpError):
            await self.write(learning)
        self.assertEqual([], learning.writes)

    async def test_a_new_lesson_gets_the_lab_in_the_same_approval(self):
        learning = Learning(lessons=[])
        result = await self.write(learning, lessonId=None, sectionId="s1", lessonTitle="Proxy", base=None)
        self.assertEqual(("n1", True), (result["lessonId"], result["createdLesson"]))
        self.assertEqual(["POST", "POST", "PUT"], [w[0] for w in learning.writes])
        self.assertEqual("LAB", learning.writes[0][2]["lessonType"])

    def test_a_code_proposal_replaces_the_cases_and_keeps_other_languages(self):
        draft = {"mode": "FUNCTION", "comparator": "VALUE", "languages": [{"runtimeId": "java-21"}], "cases": [{"id": "x"}]}
        body = lab_author.merged(draft, "CODE", {"statement": "S", "mode": "FUNCTION", "signature": {},
                                                 "solutionCode": "def f(): pass", "hints": ["h"],
                                                 "cases": [{"name": "", "input": "1", "visible": True}]}, "python-3.12")
        self.assertEqual(["python-3.12", "java-21"], [l["runtimeId"] for l in body["languages"]])
        self.assertEqual([("1", None, None)], [(c["input"], c["name"], c["expected"]) for c in body["cases"]])


class RegistrationTest(unittest.TestCase):
    def test_it_is_offered_in_the_course_chat_with_its_action(self):
        capability = registry.get(lab_author.LAB_AUTHOR_CAPABILITY)
        self.assertIn(Placement.INSTRUCTOR_COURSE.value, capability.placements)
        self.assertIsNotNone(action_types.get(lab_author.LAB_WRITE))


if __name__ == "__main__":
    unittest.main()
