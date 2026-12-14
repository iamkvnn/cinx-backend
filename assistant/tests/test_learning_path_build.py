"""A path built phase by phase: the outline first, one call per phase, and approval only once every phase is filled."""

import uuid
from datetime import datetime, timedelta, timezone

from tests.test_chat import ChatTestBase


def item(lesson: str, course: str = "c1") -> dict:
    return {"courseId": course, "lessonId": lesson}


class PathBuildTest(ChatTestBase):
    async def draft(self, events):
        from app.actions.entities import PendingAction

        required = [e for e in events if e["event"] == "action_required"]
        async with self.sessions() as db:
            return await db.get(PendingAction, required[0]["data"]["pendingAction"]["id"])

    async def test_an_answer_before_every_phase_is_filled_is_sent_back(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l1")]}),
            "Xong rồi.",
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l2")]}),
            ("learning_path_add_phase", {"phase": "C", "items": [item("c1-l3")]}),
            "Bản nháp đã sẵn sàng để bạn duyệt.",
        ])
        _, events = await self.turn(service)
        self.assertEqual(events[-1]["data"]["answer"], "Bản nháp đã sẵn sàng để bạn duyệt.")
        draft = await self.draft(events)
        self.assertIsNone(draft.payload["outline"])
        self.assertEqual(draft.version, 4)

    async def test_a_phase_not_in_the_outline_and_a_lesson_used_twice_are_refused(self):
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "Z", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l2")]}),
            ("learning_path_add_phase", {"phase": "C", "items": [item("c2-l1", "c2")]}),
            "Sẵn sàng.",
        ])
        _, events = await self.turn(service)
        results = [e["data"]["ok"] for e in events if e["event"] == "tool_result" and e["data"]["name"] == "learning_path_add_phase"]
        self.assertEqual(results, [False, True, False, True, True])

    async def test_starting_again_reshapes_the_same_draft_and_keeps_named_phases(self):
        first = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l2")]}),
            ("learning_path_add_phase", {"phase": "C", "items": [item("c1-l3")]}),
            "Sẵn sàng.",
        ])
        prepared, events = await self.turn(first)
        draft = await self.draft(events)
        second = self.service([
            ("learning_path_start", {"title": "P2", "phases": ["C", "A", "D"]}),
            ("learning_path_add_phase", {"phase": "D", "items": [item("c2-l1", "c2")]}),
            "Đã đổi.",
        ])
        _, events = await self.turn(second, message="bỏ B, thêm D", key="k2", session_id=prepared.session_id)
        self.assertNotIn("action_required", [e["event"] for e in events])
        changed = [e["data"]["changes"][0] for e in events if e["event"] == "changed"]
        self.assertEqual({c["id"] for c in changed}, {draft.id})
        async with self.sessions() as db:
            from app.actions.entities import PendingAction

            again = await db.get(PendingAction, draft.id)
        self.assertEqual([(i["phase"], i["lessonId"]) for i in again.payload["items"]],
                         [("C", "c1-l3"), ("A", "c1-l1"), ("D", "c2-l1")])
        self.assertEqual((again.payload["title"], again.payload["outline"]), ("P2", None))

    async def test_only_a_new_path_needs_three_phases(self):
        first = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B"]}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l2")]}),
            ("learning_path_add_phase", {"phase": "C", "items": [item("c1-l3")]}),
            "Sẵn sàng.",
        ])
        prepared, events = await self.turn(first)
        started = [e["data"]["ok"] for e in events if e["event"] == "tool_result" and e["data"]["name"] == "learning_path_start"]
        self.assertEqual(started, [False, True])
        draft = await self.draft(events)
        second = self.service([("learning_path_start", {"title": "P", "phases": ["C"]}), "Đã bỏ A và B."])
        await self.turn(second, message="chỉ giữ giai đoạn C", key="k2", session_id=prepared.session_id)
        async with self.sessions() as db:
            from app.actions.entities import PendingAction

            again = await db.get(PendingAction, draft.id)
        self.assertEqual([i["phase"] for i in again.payload["items"]], ["C"])

    async def test_a_draft_refused_at_approval_is_carried_into_a_new_one(self):
        from app.actions.entities import PendingAction

        first = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_start", {"title": "P", "phases": ["A", "B", "C"]}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l1")]}),
            ("learning_path_add_phase", {"phase": "B", "items": [item("c1-l2")]}),
            ("learning_path_add_phase", {"phase": "C", "items": [item("c1-l3")]}),
            "Sẵn sàng.",
        ])
        prepared, events = await self.turn(first)
        refused = await self.draft(events)
        async with self.sessions() as db:
            (await db.get(PendingAction, refused.id)).status = "FAILED"
            await db.commit()
        second = self.service([
            ("learning_path_add_phase", {"phase": "C", "items": [item("c2-l1", "c2")]}),
            "Đã đổi.",
        ])
        _, events = await self.turn(second, message="đổi giai đoạn C", key="k2", session_id=prepared.session_id)
        carried = await self.draft(events)
        self.assertNotEqual(carried.id, refused.id)
        self.assertEqual(carried.status, "PENDING")
        self.assertEqual([(i["phase"], i["lessonId"]) for i in carried.payload["items"]],
                         [("A", "c1-l1"), ("B", "c1-l2"), ("C", "c2-l1")])
        changed = [e["data"]["changes"][0] for e in events if e["event"] == "changed"]
        self.assertEqual([(c["id"], c["op"]) for c in changed], [(carried.id, "created")])

    async def test_an_unfinished_draft_cannot_be_approved(self):
        from app.actions.service import ActionService
        from app.core.problem import ProblemDetailException

        async with self.sessions() as db:
            action = await ActionService(db).propose(
                type_id="learning_path.create", payload={"title": "P", "items": [], "outline": ["A", "B", "C"]},
                actor=self.learner, persona="learner", capability_id="learner.learning_path",
                allowed_types=frozenset({"learning_path.create"}), session_id=None,
            )

            async def runner(action_id, token):
                raise AssertionError("an unfinished draft must not run")

            with self.assertRaises(ProblemDetailException) as raised:
                await ActionService(db, runner=runner).approve(action.id, self.learner, 1)
        self.assertEqual((raised.exception.status, raised.exception.code), (409, "DRAFT_INCOMPLETE"))


class ApprovedChangesTest(ChatTestBase):
    def action(self, type_id: str, payload: dict, result: dict, status: str = "EXECUTED"):
        from app.actions.entities import PendingAction

        now = datetime.now(timezone.utc)
        return PendingAction(
            id=str(uuid.uuid4()), type=type_id, version=1, status=status, actor_user_id="u1", persona="learner",
            capability_id="x", session_id=None, target_service="learning", payload=payload, preview={}, result=result,
            approver_rule="self", requires_mfa=False, idempotency_key="k", expires_at=now + timedelta(hours=1),
            created_at=now,
        )

    def test_an_executed_write_says_what_it_changed(self):
        from app.api.actions import view

        created = view(self.action("learning_path.create", {"title": "P", "items": []}, {"learningPathId": "p9"}))
        self.assertEqual(created["changed"], [{"entity": "learning_path", "id": "p9", "op": "created"}])
        replaced = view(self.action(
            "learning_path.replace_items",
            {"pathId": "p9", "title": "P", "items": [{"courseId": "c1", "lessonId": "a"}, {"courseId": "c1", "lessonId": "b"}],
             "previousLessonIds": ["a"]},
            {"learningPathId": "p9"},
        ))
        self.assertEqual(replaced["changed"], [{"entity": "learning_path", "id": "p9", "op": "updated", "keys": ["b"]}])
        plan = view(self.action("study_plan.replace", {}, {}))
        self.assertEqual(plan["changed"], [{"entity": "study_plan", "id": "me", "op": "updated"}])

    def test_a_write_not_executed_changed_nothing(self):
        from app.api.actions import view

        self.assertEqual(view(self.action("learning_path.create", {}, {}, status="PENDING"))["changed"], [])
        self.assertEqual(view(self.action("learning_path.create", {}, {}, status="FAILED"))["changed"], [])


class DraftPayloadTest(ChatTestBase):
    def test_an_outline_holds_an_empty_draft_and_lessons_only_of_its_phases(self):
        from pydantic import ValidationError

        from app.capabilities.learner.learning_path import LearningPathCreate

        LearningPathCreate(title="P", items=[], outline=["A", "B", "C"])
        with self.assertRaises(ValidationError):
            LearningPathCreate(title="P", items=[])
        with self.assertRaises(ValidationError):
            LearningPathCreate(title="P", items=[{"courseId": "c", "lessonId": "l", "phase": "Z"}], outline=["A", "B", "C"])
        with self.assertRaises(ValidationError):
            LearningPathCreate(title="P", items=[], outline=["A", "A", "B"])


    async def test_changing_one_phase_is_not_made_to_fill_the_others(self):
        from app.actions.service import ActionService

        async with self.sessions() as db:
            await ActionService(db).propose(
                type_id="learning_path.create",
                payload={"title": "P", "items": [{"courseId": "c1", "lessonId": "c1-l1", "phase": "A"}], "outline": ["A", "B", "C"]},
                actor=self.learner, persona="learner", capability_id="learner.learning_path",
                allowed_types=frozenset({"learning_path.create"}), session_id=None,
            )
        prepared, _ = await self.turn(self.service(["Chào bạn."]))
        async with self.sessions() as db:
            from sqlalchemy import update

            from app.actions.entities import PendingAction

            await db.execute(update(PendingAction).values(session_id=prepared.session_id))
            await db.commit()
        service = self.service([
            ("select_capability", {"capability_id": "learner.learning_path"}),
            ("learning_path_add_phase", {"phase": "A", "items": [item("c1-l2")]}),
            "Đã đổi giai đoạn A.",
        ])
        _, events = await self.turn(service, message="đổi giai đoạn A", key="k2", session_id=prepared.session_id)
        self.assertEqual(events[-1]["data"]["answer"], "Đã đổi giai đoạn A.")
