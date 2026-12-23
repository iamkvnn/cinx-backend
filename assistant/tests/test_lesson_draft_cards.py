"""CozX beside the editor: the question, outline, todo, artifact, draft_change and permission cards (BR-AIC-26..28),
their replay in history, and the draft's revisions, restore and per-course list."""

import json
import unittest
import unittest.mock

import httpx
from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError

# first: it silences the pydantic_ai banner and registers the capabilities
from tests import support

from pydantic_ai.messages import (ModelRequest, ModelResponse, TextPart, ToolCallPart, ToolReturnPart, UserPromptPart)
from pydantic_ai.models.function import FunctionModel

from sqlalchemy import select

from app.agent.persona import Placement
from app.agent.runtime import MAX_QUESTIONS, questions_asked
from app.api import lesson_drafts as drafts_api
from app.api.chat import REPLAYED, chat_service, session_messages
from app.core.database import get_db
from app.core.problem import ProblemDetailException, problem_detail_exception_handler, validation_exception_handler
from app.governance.service import GovernanceService
from app.lesson_drafts.entities import LessonDraft, LessonDraftRevision
from app.lesson_drafts.service import LessonDraftService, produce_first_draft, scene_changes
from app.security.auth import current_user
from app.sessions.chat import ChatRequest, ChatService
from app.sessions.entities import AgentTurn
from app.agent.deps import PageContext
from app.tools.http import ServiceClient
from app.lesson_drafts.schemas import DraftPatch, estimate_seconds
from app.lesson_drafts.service import view as lesson_view
from tests.test_lesson_drafts import INSTRUCTOR, NARRATION, FakeLearning, found, script, writer
from tests.test_lesson_drafts import OUTLINE as DRAFT_OUTLINE


class Learning(FakeLearning):
    """FakeLearning where only the caller `e1` (and the owner) may edit course c1; anyone else gets 403."""

    def __call__(self, request: httpx.Request) -> httpx.Response:
        if request.headers.get("Authorization", "").endswith(("token-e1", "token-o1")):
            return super().__call__(request)
        return httpx.Response(403, json={"code": "FORBIDDEN", "detail": "no"})


class Base(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.sessions = await support.memory_store(self)
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(Learning()))
        self.editor = support.user("e1", INSTRUCTOR)
        await support.grant_credits(self.sessions, "o1", limit=100)
        await support.grant_credits(self.sessions, "e1", limit=100)
        async with self.sessions() as db:
            await GovernanceService(db).accept_policy("e1", 1)

    async def opened(self) -> LessonDraft:
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", None, "vi", 3, DRAFT_OUTLINE)
        model, _ = writer(script())
        await produce_first_draft(self.sessions, draft.id, lambda: model, await found([]))
        async with self.sessions() as db:
            return await db.get(LessonDraft, draft.id)

    async def patch(self, draft_id, version, ops):
        async with self.sessions() as db:
            return await LessonDraftService(db, self.client).patch(
                self.editor, draft_id, DraftPatch.model_validate({"version": version, "ops": ops}))


class CardsTest(Base):
    """Each card arrives as its own SSE event, from a tool whose result the model sees only as a short note."""

    async def turn(self, steps, message="Làm bài này", session_id=None, key="k1", placement=Placement.INSTRUCTOR_LESSON_DRAFT):
        model, seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=self.client, model_resolver=lambda tier: model)
        request = ChatRequest(message=message, placement=placement, sessionId=session_id,
                              context=PageContext(courseId="c1", lessonId="l1"))
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.editor, request, key)
        return prepared, [e async for e in service.stream(self.editor, prepared)], seen

    @staticmethod
    def named(events, name):
        return [e["data"] for e in events if e["event"] == name]

    async def test_ask_user_sends_a_question_with_its_options_and_no_tool_noise(self):
        question = {"question": "Bài này cho ai?", "step": {"n": 1, "total": 2},
                    "options": [{"label": "Người mới", "hint": "không cần nền tảng"}, {"label": "Đã biết SQL"}]}
        _, events, seen = await self.turn([("ask_user", question), "Chọn giúp mình nhé."])
        [card] = self.named(events, "question")
        self.assertEqual((card["question"], card["step"], card["options"]),
                         ("Bài này cho ai?", {"n": 1, "total": 2},
                          [{"label": "Người mới", "hint": "không cần nền tảng"}, {"label": "Đã biết SQL"}]))
        self.assertEqual(len(card["id"]), 12)
        self.assertEqual([e["event"] for e in events if e["event"].startswith("tool_")], [])
        # the card ends the turn: the model is not called again for a closing sentence, and nothing of the note
        # that stands in for that call is shown
        self.assertEqual(len(seen), 1)
        self.assertEqual((events[-1]["event"], events[-1]["data"]["answer"]), ("done", ""))
        self.assertNotIn("Waiting for", str(events))
        # the history keeps the id with the tool's result, for the turn that answers it
        async with self.sessions() as db:
            turn = (await db.scalars(select(AgentTurn))).one()
        self.assertIn(card["id"], str(turn.model_messages))

    async def test_ask_user_reads_what_a_small_model_sends(self):
        # gemma on Ollama: "description" for the hint, a text step, bare strings, more than four answers
        question = {"question": "Chương này về gì?", "step": "1 of 2",
                    "options": [{"label": "Tài chính", "description": "chứng khoán"}, "Thương mại", "c", "d", "e"]}
        _, events, _ = await self.turn([("ask_user", question), "Chọn nhé."])
        [card] = self.named(events, "question")
        self.assertEqual(card["step"], {"n": 1, "total": 2})
        self.assertEqual(card["options"], [{"label": "Tài chính", "hint": "chứng khoán"}, {"label": "Thương mại"},
                                           {"label": "c"}, {"label": "d"}])

    async def test_options_must_be_two_to_four(self):
        one = {"question": "?", "options": [{"label": "a"}]}
        steps = [("ask_user", one), ("ask_user", {"question": "?", "options": [{"label": "a"}, {"label": "b"}]}), "Xong."]
        _, events, _ = await self.turn(steps)
        self.assertEqual(len(self.named(events, "question")), 1)

    async def test_at_most_three_questions_for_one_request(self):
        ask = lambda n: ("ask_user", {"question": f"Câu {n}?", "options": [{"label": "a"}, {"label": "b"}]})  # noqa: E731
        # one question a turn: the second call of the same turn is never made
        first, events, seen = await self.turn([ask(1), ask(2)])
        self.assertEqual(([c["question"] for c in self.named(events, "question")], len(seen)), (["Câu 1?"], 1))
        shown = ["Câu 1?"]
        for n in (2, 3):
            _, events, _ = await self.turn([ask(n)], message="a", session_id=first.session_id, key=f"k{n}")
            shown += [c["question"] for c in self.named(events, "question")]
        self.assertEqual(shown, ["Câu 1?", "Câu 2?", "Câu 3?"])
        # the fourth of the chain is refused, and the model goes on with what it knows
        _, events, seen = await self.turn([ask(4), "Mình dùng những gì đã biết."], message="a",
                                          session_id=first.session_id, key="k4")
        self.assertEqual(self.named(events, "question"), [])
        self.assertIn("asked 3 questions already", str(seen[1][-1].parts[0].content))
        self.assertEqual(events[-1]["data"]["answer"], "Mình dùng những gì đã biết.")

    async def test_the_limit_counts_the_earlier_turns_a_question_chain_answers(self):
        def ask(call_id):
            return ModelResponse(parts=[ToolCallPart("ask_user", {}, call_id)])

        def turn(text, *asks):
            out = [ModelRequest(parts=[UserPromptPart(text)])]
            for call_id in asks:
                out += [ask(call_id), ModelRequest(parts=[ToolReturnPart("ask_user", "ok", call_id)])]
            return out + [ModelResponse(parts=[TextPart("wait")])]

        chain = [*turn("làm bài", "a"), *turn("người mới", "b"), *turn("10 phút", "c"), *turn("ok")]
        self.assertEqual(questions_asked(chain), 3)
        # a new request after an answer that asked nothing starts again
        fresh = [*chain, *turn("bài khác")]
        self.assertEqual(questions_asked(fresh), 0)
        self.assertEqual(MAX_QUESTIONS, 3)

    async def test_the_cards_exist_only_on_the_instructors_authoring_pages(self):
        seen_tools = []

        async def stream(messages, info):
            seen_tools.append({tool.name for tool in info.function_tools})
            yield "ok"

        model = FunctionModel(stream_function=stream)
        service = ChatService(self.sessions, client=self.client, model_resolver=lambda tier: model)
        offered = {}
        for placement in (Placement.INSTRUCTOR_LESSON_DRAFT, Placement.INSTRUCTOR_COURSE, Placement.INSTRUCTOR_STUDIO):
            # the studio is the one authoring page that is not bound to a course
            context = PageContext() if placement is Placement.INSTRUCTOR_STUDIO else PageContext(courseId="c1", lessonId="l1")
            async with self.sessions() as db:
                prepared = await service.prepare(db, self.editor,
                                                 ChatRequest(message="hi", placement=placement, context=context),
                                                 f"k-{placement.value}")
            [_ async for _ in service.stream(self.editor, prepared)]
            offered[placement], seen_tools[:] = set().union(*seen_tools), []
        cards = {"ask_user", "propose_scene_outline", "report_progress", "request_build"}
        self.assertTrue(cards <= offered[Placement.INSTRUCTOR_LESSON_DRAFT] and cards <= offered[Placement.INSTRUCTOR_COURSE])
        self.assertFalse(cards & offered[Placement.INSTRUCTOR_STUDIO])

    async def test_outline_and_todo_events_and_the_same_todo_id_updates(self):
        outline = {"title": "Lỗi đánh chỉ mục", "items": [{"kind": "title", "title": "Mở đầu", "seconds": 10},
                                                         {"kind": "bullets", "title": "Thứ tự cột", "seconds": 45}]}
        todo = lambda state: {"title": "Viết bản nháp", "id": "draft", "percent": 50,  # noqa: E731
                              "items": [{"label": "Đọc tài liệu", "state": "done"},
                                        {"label": "Viết cảnh", "state": state, "note": "2/5"}]}
        steps = [("report_progress", todo("doing")), ("report_progress", todo("done")),
                 ("propose_scene_outline", outline), "Never said: the outline ends the turn."]
        _, events, seen = await self.turn(steps)
        self.assertEqual(len(seen), 3)
        [card] = self.named(events, "outline")
        self.assertEqual((card["title"], card["items"][1]), ("Lỗi đánh chỉ mục", {"kind": "bullets", "title": "Thứ tự cột",
                                                                                   "seconds": 45}))
        first, second = self.named(events, "todo")
        self.assertEqual((first["id"], second["id"], first["percent"], first["items"][1]),
                         ("draft", "draft", 50, {"label": "Viết cảnh", "state": "doing", "note": "2/5"}))
        self.assertEqual(second["items"][1]["state"], "done")

    async def test_reading_and_editing_the_draft_send_artifact_and_draft_change(self):
        draft = await self.opened()
        edit = {"draft_id": draft.id, "version": 2, "summary": "Rút gọn cảnh 2",
                "ops": [{"op": "update", "sceneId": "s2", "narration": "Ngắn thôi."},
                        {"op": "insert", "index": 1, "sceneId": "n1",
                         "scene": {"kind": "bullets", "heading": "Mới", "lines": ["a"], "narration": "Cảnh mới."}},
                        {"op": "delete", "sceneId": "s3"}]}
        _, events, seen = await self.turn([("lesson_draft_read", {}), ("lesson_draft_edit", edit), "Đã sửa."])
        read_card, edit_card = self.named(events, "artifact")
        self.assertEqual((read_card["kind"], read_card["draftId"], read_card["lessonId"], read_card["title"],
                          read_card["status"], read_card["version"], read_card["sceneCount"]),
                         ("lesson_draft", draft.id, "l1", "Lỗi đánh chỉ mục", "OPEN", 2, 3))
        self.assertEqual((edit_card["version"], edit_card["sceneCount"]), (3, 3))
        [change] = self.named(events, "draft_change")
        self.assertEqual((change["draftId"], change["version"], change["summary"]), (draft.id, 3, "Rút gọn cảnh 2"))
        by_scene = {s["sceneId"]: s for s in change["scenes"]}
        self.assertEqual(by_scene["s2"]["after"], "Ngắn thôi.")
        self.assertIn("danh bạ", by_scene["s2"]["before"])
        self.assertEqual(by_scene["n1"], {"sceneId": "n1", "heading": "Mới", "after": "Cảnh mới."})
        self.assertEqual(set(by_scene["s3"]), {"sceneId", "heading", "before"})
        # the existing changed entry stays, and the model is not sent the before and after again
        [changed] = self.named(events, "changed")
        self.assertEqual(changed["changes"][0]["entity"], "lesson_draft")
        self.assertNotIn("danh bạ", str(seen[2][-1].parts[0].content))

    async def test_reading_a_failed_draft_tells_the_model_it_failed_and_why(self):
        draft = await self.opened()
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
            row.status, row.error, row.reason = "FAILED", "QUOTA_EXCEEDED", "No AI credits left in this period"
            await db.commit()
        _, _, seen = await self.turn([("lesson_draft_read", {}), "Bản nháp bị lỗi."])
        read_back = str(seen[1][-1].parts[0].content)
        self.assertIn("nothing is running", read_back)
        self.assertIn("No AI credits left in this period", read_back)

    async def test_a_change_without_a_summary_is_counted(self):
        draft = await self.opened()
        edit = {"draft_id": draft.id, "version": 2, "ops": [{"op": "update", "sceneId": "s2", "heading": "Khác"}]}
        _, events, _ = await self.turn([("lesson_draft_edit", edit), "Xong."])
        [change] = self.named(events, "draft_change")
        # only the on-screen text changed, so that is what the card compares
        self.assertEqual(change["summary"], "1 updated")
        self.assertEqual((change["scenes"][0]["before"].split("\n")[0], change["scenes"][0]["after"].split("\n")[0]),
                         ("Thứ tự cột", "Khác"))

    async def test_request_build_sends_a_permission_card_and_starts_nothing(self):
        draft = await self.opened()
        calls = []
        self.client = ServiceClient(support.FakeExchanger(), transport=httpx.MockTransport(
            lambda request: calls.append(request.url.path) or Learning()(request)))
        _, events, _ = await self.turn([("request_build", {"draft_id": draft.id}), "Bấm nút nhé."])
        [card] = self.named(events, "permission")
        self.assertEqual(card, {"kind": "build_video", "draftId": draft.id, "lessonId": "l1",
                                "seconds": 4 * estimate_seconds(NARRATION), "voice": None})
        # nothing but the editor check reached learning: no ai-builds call
        self.assertFalse([path for path in calls if "ai-builds" in path])

    async def test_request_build_refuses_a_draft_that_is_not_on_screen(self):
        await self.opened()
        _, events, _ = await self.turn([("request_build", {"draft_id": "other"}),
                                        ("request_build", {"draft_id": "other"}), "Không được."], key="k2")
        self.assertEqual(self.named(events, "permission"), [])

    async def test_the_six_cards_are_replayed_in_history(self):
        self.assertTrue({"question", "outline", "todo", "artifact", "draft_change", "permission"} <= REPLAYED)
        draft = await self.opened()
        question = {"question": "Bao lâu?", "options": [{"label": "3 phút"}, {"label": "5 phút"}]}
        prepared, _, _ = await self.turn([("ask_user", question), "Chọn nhé."])
        _, _, _ = await self.turn([("lesson_draft_read", {}), "Đây là bản nháp."], session_id=prepared.session_id,
                                  key="k2", message="5 phút")
        with unittest.mock.patch.object(chat_service, "client", self.client):
            async with self.sessions() as db:
                body = await session_messages(prepared.session_id, db=db, user=self.editor)
        first, second = body["turns"]
        self.assertEqual([e["event"] for e in first["events"]], ["question"])
        self.assertEqual([e["data"]["draftId"] for e in second["events"] if e["event"] == "artifact"], [draft.id])


class SceneChangesTest(unittest.TestCase):
    def scene(self, scene_id, narration="n", heading="h", lines=()):
        return {"id": scene_id, "kind": "bullets", "heading": heading, "lines": list(lines), "narration": narration}

    def test_update_insert_delete_and_a_move_alone(self):
        before = [self.scene("a", "một"), self.scene("b", "hai"), self.scene("c", "ba")]
        after = [self.scene("c", "ba"), self.scene("a", "một mới"), self.scene("d", "bốn")]
        self.assertEqual(scene_changes(before, after), [
            {"sceneId": "a", "heading": "h", "before": "một", "after": "một mới"},
            {"sceneId": "d", "heading": "h", "after": "bốn"},
            {"sceneId": "b", "heading": "h", "before": "hai"},
        ])
        self.assertEqual(scene_changes(before, [before[2], before[0], before[1]]), [])


class RevisionsTest(Base):
    async def asyncSetUp(self):
        await super().asyncSetUp()
        self.draft = await self.opened()
        # two changes: v2 -> v3 (heading), v3 -> v4 (delete)
        await self.patch(self.draft.id, 2, [{"op": "update", "sceneId": "s1", "heading": "Một"}])
        await self.patch(self.draft.id, 3, [{"op": "delete", "sceneId": "s3"}])
        self.http = self.api(self.editor)

    def api(self, who):
        app = FastAPI()
        app.include_router(drafts_api.router)
        app.add_exception_handler(ProblemDetailException, problem_detail_exception_handler)
        app.add_exception_handler(RequestValidationError, validation_exception_handler)

        async def db():
            async with self.sessions() as session:
                yield session

        app.dependency_overrides[get_db] = db
        app.dependency_overrides[current_user] = lambda: who
        patcher = unittest.mock.patch.object(drafts_api, "service_client", self.client)
        patcher.start()
        self.addCleanup(patcher.stop)
        http = httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")
        self.addAsyncCleanup(http.aclose)
        return http

    @property
    def base(self):
        return f"/api/v1/assistant/instructor/lesson-drafts/{self.draft.id}"

    async def test_the_retry_route_refuses_a_draft_that_did_not_fail(self):
        response = await self.http.post(f"{self.base}/retry")
        self.assertEqual(response.status_code, 409)

    async def test_the_course_lists_its_drafts_without_scenes(self):
        response = await self.http.get("/api/v1/assistant/instructor/courses/c1/lesson-drafts")
        self.assertEqual(response.status_code, 200)
        [item] = response.json()["items"]
        self.assertEqual({k: item[k] for k in ("id", "lessonId", "status", "version", "sceneCount")},
                         {"id": self.draft.id, "lessonId": "l1", "status": "OPEN", "version": 4, "sceneCount": 2})
        self.assertEqual(set(item), {"id", "lessonId", "lessonType", "status", "version", "sceneCount", "seconds", "progress", "updatedAt"})
        self.assertGreater(item["seconds"], 0)

    async def test_revisions_are_listed_newest_first_and_read_by_version(self):
        listed = (await self.http.get(f"{self.base}/revisions")).json()["items"]
        self.assertEqual([(r["version"], r["actor"], r["actorId"], r["sceneCount"]) for r in listed],
                         [(3, "instructor", "e1", 3), (2, "instructor", "e1", 3)])
        self.assertIn("createdAt", listed[0])
        read = (await self.http.get(f"{self.base}/revisions/2")).json()
        self.assertEqual((read["version"], read["scenes"][0]["heading"]), (2, "Lỗi đánh chỉ mục"))
        self.assertEqual((await self.http.get(f"{self.base}/revisions/9")).status_code, 404)

    async def test_restore_writes_a_new_version_and_can_itself_be_undone(self):
        response = await self.http.post(f"{self.base}/revisions/2/restore", json={"version": 4})
        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertEqual((body["version"], len(body["scenes"]), body["scenes"][0]["heading"]),
                         (5, 3, "Lỗi đánh chỉ mục"))
        listed = (await self.http.get(f"{self.base}/revisions")).json()["items"]
        self.assertEqual([(r["version"], r["sceneCount"]) for r in listed], [(4, 2), (3, 3), (2, 3)])
        # undo the restore: revision 4 holds the two scenes the restore replaced
        undone = (await self.http.post(f"{self.base}/revisions/4/restore", json={"version": 5})).json()
        self.assertEqual((undone["version"], len(undone["scenes"]), undone["scenes"][0]["heading"]), (6, 2, "Một"))

    async def test_a_stale_version_is_a_conflict_and_an_unknown_revision_is_not_found(self):
        stale = await self.http.post(f"{self.base}/revisions/2/restore", json={"version": 3})
        self.assertEqual((stale.status_code, stale.json()["code"]), (409, "CONFLICT"))
        unknown = await self.http.post(f"{self.base}/revisions/9/restore", json={"version": 4})
        self.assertEqual(unknown.status_code, 404)
        async with self.sessions() as db:
            self.assertEqual((await db.get(LessonDraft, self.draft.id)).version, 4)

    async def test_revisions_are_kept_at_thirty(self):
        for version in range(4, 40):
            await self.patch(self.draft.id, version, [{"op": "update", "sceneId": "s1", "heading": f"v{version}"}])
        listed = (await self.http.get(f"{self.base}/revisions")).json()["items"]
        self.assertEqual((len(listed), listed[0]["version"], listed[-1]["version"]), (30, 39, 10))

    async def test_someone_who_cannot_edit_the_course_gets_not_found_everywhere(self):
        stranger = self.api(support.user("s1", INSTRUCTOR))
        for method, path, body in (
                ("get", "/api/v1/assistant/instructor/courses/c1/lesson-drafts", None),
                ("get", f"{self.base}/revisions", None), ("get", f"{self.base}/revisions/2", None),
                ("post", f"{self.base}/revisions/2/restore", {"version": 4})):
            response = await (stranger.get(path) if method == "get" else stranger.post(path, json=body))
            self.assertEqual(response.status_code, 404, path)
        async with self.sessions() as db:
            self.assertEqual((await db.get(LessonDraft, self.draft.id)).version, 4)

    async def test_a_learner_account_is_forbidden(self):
        learner = self.api(support.user("l1", support.LEARNER_PERMISSIONS))
        self.assertEqual((await learner.get(f"{self.base}/revisions")).status_code, 403)
        self.assertEqual((await learner.post(f"{self.base}/revisions/2/restore", json={"version": 4})).status_code, 403)

    async def test_a_restore_needs_the_current_version_in_its_body(self):
        self.assertEqual((await self.http.post(f"{self.base}/revisions/2/restore", json={})).status_code, 400)


if __name__ == "__main__":
    unittest.main()


OUTLINE = {"title": "Lỗi đánh chỉ mục", "items": [{"kind": "title", "title": "Lỗi đánh chỉ mục", "seconds": 20},
                                                 {"kind": "bullets", "title": "Ba lỗi hay gặp", "seconds": 30},
                                                 {"kind": "takeaway", "title": "Ghi nhớ", "seconds": 15}]}


def scene_answer(kind: str, heading: str) -> dict:
    # what the model returns for a scene of a known kind: no kind or heading, those are the outline's
    if kind == "title":
        return {"subtitle": "dòng", "intro": NARRATION, "citations": []}
    points = [{"line": "Cột đứng đầu", "say": NARRATION}, {"line": "Danh bạ theo họ", "say": NARRATION}]
    return {"points": points if kind == "bullets" else points[:1], "citations": []}


class OutlinedDraftTest(Base):
    """A first draft is started by the agent from an outline the instructor answered, and written scene by scene."""

    named = staticmethod(CardsTest.named)

    async def asyncSetUp(self):
        await super().asyncSetUp()
        self.started: list[str] = []

    async def turn(self, steps, message="Làm bài này", session_id=None, key="k1", approve=None, answer=None):
        model, seen = support.scripted_model(steps)
        service = ChatService(self.sessions, client=self.client, model_resolver=lambda tier: model)
        original = service._deps

        def deps(db, user, prepared):
            built = original(db, user, prepared)
            # the job is started by hand below: no DBOS in a unit test
            built.lesson_drafts._drafts.starter = self._started
            return built

        service._deps = deps
        request = ChatRequest(message=message, placement=Placement.INSTRUCTOR_LESSON_DRAFT, sessionId=session_id,
                              context=PageContext(courseId="c1", lessonId="l1"), approve=approve, answer=answer)
        async with self.sessions() as db:
            prepared = await service.prepare(db, self.editor, request, key)
        return prepared, [e async for e in service.stream(self.editor, prepared)], seen

    async def _started(self, draft_id: str) -> None:
        self.started.append(draft_id)

    async def test_nothing_is_written_in_the_turn_that_shows_the_outline(self):
        steps = [("propose_scene_outline", OUTLINE), "Bạn xem dàn ý nhé."]
        prepared, events, _ = await self.turn(steps)
        [outline] = self.named(events, "outline")
        # the same turn tries to start: refused, because the instructor has not answered the outline yet
        steps = [("propose_scene_outline", OUTLINE), ("lesson_draft_start", {"outline_id": "unknown"}), "Chờ bạn duyệt."]
        _, events, _ = await self.turn(steps, session_id=prepared.session_id, key="k2")
        self.assertEqual(self.named(events, "artifact"), [])
        self.assertEqual(self.started, [])
        self.assertTrue(outline["id"])

    async def test_an_approved_outline_starts_a_draft_that_fills_scene_by_scene(self):
        prepared, events, _ = await self.turn([("propose_scene_outline", OUTLINE), "Bạn xem dàn ý nhé."])
        [outline] = self.named(events, "outline")
        steps = [("lesson_draft_start", {"outline_id": outline["id"], "language": "vi"}), "Mình đang viết."]
        _, events, seen = await self.turn(steps, message="Duyệt", session_id=prepared.session_id, key="k2",
                                          approve=outline["id"])
        self.assertEqual(self.named(events, "outline_approved"), [{"id": outline["id"]}])
        # the model is told which outline was approved
        self.assertIn(f"approved outline {outline['id']}", str(seen[0]))
        [card] = self.named(events, "artifact")
        self.assertEqual((card["status"], card["sceneCount"]), ("DRAFTING", 3))
        [draft_id] = self.started
        async with self.sessions() as db:
            draft = await db.get(LessonDraft, draft_id)
            self.assertEqual(lesson_view(draft)["progress"], {"done": 0, "total": 3})
            self.assertTrue(all(s["pending"] and not s["narration"] for s in draft.scenes))

        # the job: one model call per scene, each saved as it lands
        model, prompts = writer([scene_answer(i["kind"], i["title"]) for i in OUTLINE["items"]])
        self.assertEqual(await produce_first_draft(self.sessions, draft_id, lambda: model, await found([])), "open")
        self.assertEqual(len(prompts), 3)
        self.assertIn(">> 2. [bullets]", prompts[1])
        async with self.sessions() as db:
            draft = await db.get(LessonDraft, draft_id)
            body = lesson_view(draft)
        self.assertEqual((body["status"], body["version"], body["progress"]), ("OPEN", 2, None))
        # the approved headings win over what the model returned; nothing stays pending
        self.assertEqual([s["heading"] for s in body["scenes"]], [i["title"] for i in OUTLINE["items"]])
        self.assertTrue(all("pending" not in s and s["narration"] for s in body["scenes"]))
        self.assertGreater(draft.credits, 0)

    async def test_a_scene_that_cannot_be_written_fails_the_draft_and_charges_nothing(self):
        async with self.sessions() as db:
            from app.lesson_drafts.service import skeleton
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "Lỗi", "vi", 2,
                                                                     OUTLINE["items"])
            self.assertEqual(len(skeleton(OUTLINE["items"])), 3)
        bad = {"points": [], "citations": []}
        model, _ = writer([scene_answer("title", "Lỗi đánh chỉ mục"), bad, bad, bad])
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "failed")
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
            self.assertEqual((row.status, row.error, row.credits), ("FAILED", "VALIDATION_FAILED", 0))
            # what was written stays on the row, so a retry need not start from nothing
            self.assertFalse(row.scenes[0].get("pending"))

    async def test_a_failed_draft_is_written_again_from_its_outline_and_an_open_one_is_not(self):
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "Lỗi", "vi", 2,
                                                                     OUTLINE["items"])
        with self.assertRaises(ProblemDetailException) as refused:
            async with self.sessions() as db:
                await LessonDraftService(db, self.client).retry(self.editor, draft.id, self._started)
        self.assertEqual(refused.exception.status, 409)
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
            row.status, row.error, row.reason = "FAILED", "QUOTA_EXCEEDED", "No AI credits left in this period"
            await db.commit()
        async with self.sessions() as db:
            again = await LessonDraftService(db, self.client).retry(self.editor, draft.id, self._started)
        self.assertEqual((again.status, again.error, again.reason), ("DRAFTING", None, None))
        self.assertEqual(self.started, [draft.id])

    async def test_a_failed_draft_is_not_written_again_when_no_credits_are_left(self):
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "Lỗi", "vi", 2,
                                                                     OUTLINE["items"])
            row = await db.get(LessonDraft, draft.id)
            row.status = "FAILED"
            await db.commit()
        from app.billing.credits import CreditService

        # the course owner pays for the draft: spend all of the 100 credits the setup gave
        async with self.sessions() as db:
            await CreditService(db).reserve("o1", "all", 100)
        async with self.sessions() as db:
            await CreditService(db).settle("all", 100)
        with self.assertRaises(ProblemDetailException) as refused:
            async with self.sessions() as db:
                await LessonDraftService(db, self.client).retry(self.editor, draft.id, self._started)
        self.assertEqual(refused.exception.status, 429)
        self.assertEqual(self.started, [])

    async def test_a_retry_starts_its_workflow_under_a_fresh_key(self):
        from app.lesson_drafts import workflow

        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "Lỗi", "vi", 2,
                                                                     OUTLINE["items"])
        keys: list[str] = []

        class Key:
            def __init__(self, key: str):
                keys.append(key)

            def __enter__(self):
                return self

            def __exit__(self, *exc):
                return False

        with unittest.mock.patch.object(workflow, "SetWorkflowID", Key), \
                unittest.mock.patch.object(workflow.DBOS, "start_workflow_async",
                                           unittest.mock.AsyncMock()) as start:
            await workflow.start_lesson_draft(draft.id, "first")
            async with self.sessions() as db:
                row = await db.get(LessonDraft, draft.id)
                row.status, row.run_id = "FAILED", "first"
                await db.commit()
            async with self.sessions() as db:
                again = await LessonDraftService(db, self.client).retry(self.editor, draft.id)
        self.assertNotEqual(again.run_id, "first")
        self.assertEqual(keys, [f"lesson-draft-{draft.id}-first", f"lesson-draft-{draft.id}-{again.run_id}"])
        self.assertEqual(start.await_count, 2)

    async def test_a_code_scene_without_code_is_refused_and_written_again(self):
        outline = [{"kind": "title", "title": "WHERE", "seconds": 10}, {"kind": "code", "title": "Ví dụ lọc", "seconds": 30}]
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "WHERE", "vi", 1, outline)
        no_code = {"notice": {"line": "chú ý điều kiện (P1: Ví dụ lọc)", "say": "Chú ý điều kiện lọc."},
                   "walk": [{"to_line": 1, "say": "Câu lệnh lọc giá trên 500."}], "citations": []}
        with_code = {**no_code, "code": "SELECT * FROM sp WHERE gia > 500;"}
        model, prompts = writer([scene_answer("title", "WHERE"), no_code, with_code])
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "open")
        # the retry is told what was missing
        self.assertIn("Return a complete code scene matching the requested JSON schema.", prompts[2])
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
        self.assertEqual(row.scenes[1]["code"], "SELECT * FROM sp WHERE gia > 500;")
        # a passage ref written into the on-screen line is taken out
        self.assertEqual(row.scenes[1]["lines"], ["chú ý điều kiện"])

    async def test_a_title_scene_drops_its_label_and_a_subtitle_that_repeats_the_heading_is_written_again(self):
        outline = [{"kind": "title", "title": "WHERE", "seconds": 10}, {"kind": "takeaway", "title": "Nhớ", "seconds": 10}]
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "WHERE", "vi", 1, outline)
        repeated = {"subtitle": "title: WHERE\nWHERE", "intro": NARRATION, "citations": []}
        labelled = {**repeated, "subtitle": "kind: title\nsubtitle: Lọc dữ liệu cho người quen Excel\n\n[WHERE]"}
        model, prompts = writer([repeated, labelled, scene_answer("takeaway", "Nhớ")])
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "open")
        self.assertIn("repeats the heading", prompts[1])
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
        self.assertEqual(row.scenes[0]["lines"], ["Lọc dữ liệu cho người quen Excel"])

    async def test_a_title_scene_whose_subtitle_keeps_repeating_the_heading_is_kept_without_one(self):
        outline = [{"kind": "title", "title": "WHERE", "seconds": 10}, {"kind": "takeaway", "title": "Nhớ", "seconds": 10}]
        async with self.sessions() as db:
            draft = await LessonDraftService(db, self.client).create(self.editor, "c1", "l1", "WHERE", "vi", 1, outline)
        repeated = {"subtitle": "WHERE", "intro": NARRATION, "citations": []}
        model, _ = writer([repeated, repeated, repeated, scene_answer("takeaway", "Nhớ")])
        self.assertEqual(await produce_first_draft(self.sessions, draft.id, lambda: model, await found([])), "open")
        async with self.sessions() as db:
            row = await db.get(LessonDraft, draft.id)
        self.assertEqual(row.scenes[0]["lines"], [])

    async def test_a_picked_option_is_recorded_against_its_question(self):
        question = {"question": "Bài này cho ai?", "options": [{"label": "Người mới"}, {"label": "Đã biết SQL"}]}
        prepared, events, _ = await self.turn([("ask_user", question), "Chọn nhé."])
        [card] = self.named(events, "question")
        from app.sessions.chat import CardAnswer
        _, events, _ = await self.turn(["Được."], message="Đã biết SQL", session_id=prepared.session_id, key="k2",
                                       answer=CardAnswer(questionId=card["id"], option=1))
        self.assertEqual(self.named(events, "question_answered"), [{"id": card["id"], "option": 1}])
        # an answer to a card that was never shown records nothing
        _, events, _ = await self.turn(["Được."], message="x", session_id=prepared.session_id, key="k3",
                                       answer=CardAnswer(questionId="nope", option=0))
        self.assertEqual(self.named(events, "question_answered"), [])

