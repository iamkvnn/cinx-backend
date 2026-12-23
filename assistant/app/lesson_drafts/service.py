"""Lesson drafts: a script of scenes per VIDEO or ARTICLE lesson that its authors and CozX edit (UC-AIC-01, 02).

The draft is assistant's own data. Learning sees it only when an author exports it (`GET /internal/lesson-drafts/{id}`)
and attaches the result with their own token, so nothing reaches learners without that approval (BR-AIC-01).
"""

import copy
import logging
import uuid
from collections.abc import Awaitable, Callable
from datetime import datetime, timedelta, timezone
from typing import Any, Literal

import anyio
from pydantic import ValidationError
from pydantic_ai import RunUsage
from pydantic_ai.exceptions import ModelAPIError
from pydantic_ai.models import Model
from sqlalchemy import delete, select, update
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.billing.credits import CreditService
from app.billing.entities import CreditReservation
from app.core.config import settings
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.knowledge.embedder import EmbeddingError
from app.knowledge.service import KnowledgeService
from app.lesson_drafts.alignment import match_cues
from app.lesson_drafts.cues import even_cues, even_steps, keep_cues, keep_steps, sentence_count
from app.lesson_drafts.entities import LessonDraft, LessonDraftFailure, LessonDraftRevision
from app.lesson_drafts.icons import drop_unknown
from app.lesson_drafts.illustrations import allowed_for, check_illustration, draw
from app.lesson_drafts.layout_check import check_layout_set, check_variant
from app.lesson_drafts.layouts import applicable, settle_slot
from app.lesson_drafts.schemas import (FAMILY_A, LAYOUTS_OF_KIND, DeleteScene, DraftPatch, InsertScene, MAX_SCENES, MoveScene,
                                       Scene, SceneOp, UpdateScene, estimate_seconds)
from app.llm.gateway import ModelTier
from app.models.jobs import JobHold, key_refusal
from app.models.service import AUTO, CREDITS, Choice, ModelCatalog, Resolved
from app.lesson_drafts.writer import MAX_BRIEF_CHARS, Passage, lesson_model, write_scene
from app.security.auth import RequestUser
from app.tools.course import editable_or_published
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


# registered in app/capabilities/instructor/lesson_author.py, so the admin kill switch governs drafts too (BR-AIC-18)
LESSON_AUTHOR_CAPABILITY = "instructor.lesson_author"
LESSON_TYPES = frozenset({"VIDEO", "ARTICLE"})
LANGUAGES = frozenset({"vi", "en"})
MIN_MINUTES, MAX_MINUTES = 1, 20
KEPT_REVISIONS = 30
# one scene of an outlined draft; short enough for a proxy that cuts a request at 100 s
SCENE_DEADLINE_SECONDS = 90.0
# one illustration's drawing, with its one send-back
ILLUSTRATION_DEADLINE_SECONDS = 120.0
PASSAGES = 10
Actor = Literal["instructor", "agent"]


def now() -> datetime:
    return datetime.now(timezone.utc)


def new_scene_id() -> str:
    return uuid.uuid4().hex[:12]


async def course_for_editor(client: ServiceClient, user: RequestUser, course_id: str) -> dict[str, Any]:
    """The course row learning shows its editors (ownerId, myRole); 404 unless the caller may edit it (BR-AIC-13)."""
    try:
        return await client.request(LEARNING, "GET", f"/api/v1/learning/instructor/courses/{course_id}", user.token)
    except ToolHttpError as exc:
        if exc.status in (403, 404):
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course not found") from exc
        raise ProblemDetailException(503, "UPSTREAM_UNAVAILABLE", "Learning is unreachable", retryable=True) from exc


async def lesson_in_course(client: ServiceClient, user: RequestUser, course_id: str, lesson_id: str) -> dict[str, Any]:
    """The lesson's title, type and section title from the curriculum the editor shows."""
    try:
        body = await editable_or_published(client, user.token, course_id, "/curriculum")
    except ToolHttpError as exc:
        if exc.status in (403, 404):
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Course not found") from exc
        raise ProblemDetailException(503, "UPSTREAM_UNAVAILABLE", "Learning is unreachable", retryable=True) from exc
    for section in body.get("sections") or []:
        for lesson in section.get("lessons") or []:
            if lesson.get("id") == lesson_id:
                return {"title": lesson.get("title") or "", "lessonType": lesson.get("lessonType"),
                        "section": section.get("title") or ""}
    raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Lesson not found in this course")


async def lesson_author_disabled(db: AsyncSession) -> bool:
    return LESSON_AUTHOR_CAPABILITY in await GovernanceService(db).disabled_ids()


def unsourced(scene: dict) -> bool:
    """An AI scene with nothing to point back to (BR-AIC-09); an author's own scene never counts."""
    return scene.get("origin") == "ai" and not scene.get("sources")


def reshape(scene: dict) -> dict:
    """A scene whose kind changed, redrawn from the text it already has (the inspector's kind switch)."""
    lines = [line for line in scene.get("lines") or [] if line]
    if scene["kind"] == "compare" and len(scene.get("columns") or []) != 2:
        half = (len(lines) + 1) // 2
        scene["columns"] = [{"title": "", "items": lines[:half][:6]}, {"title": "", "items": lines[half:][:6]}]
    if scene["kind"] == "code" and not (scene.get("code") or "").strip():
        scene["code"] = "\n".join(lines) or "…"
    return scene


def refit(before: dict, merged: dict, changes: dict, actor: Actor) -> dict:
    """The layout, cues and steps of an edited scene. What the editor sent stands; the rest is kept or recomputed:
    an author's edit keeps cues and nulls those past the last sentence, CozX's rewrite of the lines (or of the
    narration into a different number of sentences) puts each line on the sentence that says it."""
    kind = merged["kind"]
    if "layout" in changes:
        merged["layoutBy"] = "author" if changes["layout"] else None
    elif merged.get("layout") and (before.get("kind") != kind or
                                   merged["layout"] in FAMILY_A and merged["layout"] not in LAYOUTS_OF_KIND[kind]):
        # a variant of another kind is no variant of this one (a set's id is told from its kind only by the switch)
        merged["layout"], merged["layoutBy"] = None, None
    if before.get("kind") != kind and "page" not in changes:
        # a page was drawn for the content of its kind
        merged["page"] = None
    lines, narration, code = merged.get("lines") or [], merged.get("narration") or "", merged.get("code")
    lines_changed = "lines" in changes and changes["lines"] != before.get("lines")
    if "icons" not in changes and (lines_changed or len(merged.get("icons") or lines) != len(lines)):
        # an icon belongs to the line it was picked for: rewritten lines have none until CozX picks again
        merged["icons"] = None
    # the number of sentences is what a cue map rests on
    restructured = sentence_count(narration) != sentence_count(before.get("narration") or "")
    if changes.get("cues") is None:
        if "cues" in changes:
            merged["cues"] = even_cues(lines, narration)
        elif actor == "agent" and (lines_changed or restructured):
            # CozX sent the narration as one block: each line goes to the sentence that says it
            merged["cues"] = match_cues(lines, narration)
        else:
            merged["cues"] = keep_cues(merged.get("cues"), lines, narration)
    if kind != "code":
        merged["steps"] = None
    elif changes.get("steps") is None:
        if "steps" in changes or (actor == "agent" and "code" in changes and changes["code"] != before.get("code")):
            merged["steps"] = even_steps(code, narration)
        else:
            merged["steps"] = keep_steps(merged.get("steps"), code, narration)
    return merged


def checked_design(scene: dict, where: str) -> dict:
    """The scene's own page and illustration, checked and normalised (a page's small faults clamped); 400 on a fault.
    Structure and rules only: the text-fit estimate ran where the page was designed, which knew the course's font."""
    if scene.get("page") is not None:
        found = check_variant(scene["kind"], scene["page"], [scene], fit=False)
        if not found.ok:
            raise ProblemDetailException(400, "VALIDATION_FAILED", f"{where}: page: " + "; ".join(found.problems[:4]))
        scene = {**scene, "page": found.layout_set}
    if scene.get("illustration") is not None:
        problems = check_illustration(scene["illustration"])
        if problems:
            raise ProblemDetailException(400, "VALIDATION_FAILED", f"{where}: illustration: " + "; ".join(problems[:4]))
    return scene


def checked_set(raw: dict[str, Any] | None) -> dict[str, Any] | None:
    """The lesson's layout set checked for shape and rules (not the text fit: it is not known here) and normalised; null
    stays null (the lesson then uses the course's set). 400 on a fault."""
    if raw is None:
        return None
    found = check_layout_set(raw, None, fit=False)
    if not found.ok:
        raise ProblemDetailException(400, "VALIDATION_FAILED", "Layout set: " + "; ".join(found.problems[:4]))
    return found.layout_set


def apply_ops(scenes: list[dict], ops: list[SceneOp], actor: Actor) -> tuple[list[dict], list[str]]:
    """The scenes after the operations, and the ids of the scenes they changed or added. Raises 400 on a bad op."""
    result = copy.deepcopy(scenes)
    touched: list[str] = []

    def index_of(scene_id: str) -> int:
        for i, scene in enumerate(result):
            if scene["id"] == scene_id:
                return i
        raise ProblemDetailException(400, "VALIDATION_FAILED", f"No scene {scene_id} in this draft")

    for op in ops:
        if isinstance(op, UpdateScene):
            i = index_of(op.sceneId)
            changes = drop_unknown(op.model_dump(exclude={"op", "sceneId"}, exclude_unset=True))
            merged = {**result[i], **changes}
            if actor == "instructor" and changes:
                merged["origin"] = "instructor"
            elif any(key in changes and changes[key] != result[i].get(key)
                     for key in ("heading", "lines", "narration", "code", "columns")):
                # A rewrite cannot inherit citations or a provenance note about the old wording.
                merged.update(origin="ai", sources=[], aiContribution="")
            merged["seconds"] = estimate_seconds(merged.get("narration") or "")
            try:
                refitted = Scene.model_validate(refit(result[i], reshape(merged), changes, actor)).model_dump()
            except ValidationError as exc:
                raise ProblemDetailException(400, "VALIDATION_FAILED",
                                             f"Scene {op.sceneId}: {exc.errors()[0]['msg']}") from exc
            result[i] = checked_design(refitted, f"Scene {op.sceneId}")
            touched.append(op.sceneId)
        elif isinstance(op, InsertScene):
            if len(result) >= MAX_SCENES:
                raise ProblemDetailException(400, "VALIDATION_FAILED", f"A draft holds at most {MAX_SCENES} scenes")
            scene_id = op.sceneId or new_scene_id()
            if any(s["id"] == scene_id for s in result):
                raise ProblemDetailException(400, "VALIDATION_FAILED", f"Scene {scene_id} already exists")
            content = drop_unknown(op.scene.model_dump())
            if content["cues"] is None:
                content["cues"] = even_cues(content["lines"], content["narration"])
            if content["steps"] is None and content["kind"] == "code":
                content["steps"] = even_steps(content["code"], content["narration"])
            try:
                scene = Scene(id=scene_id, seconds=estimate_seconds(content["narration"]), sources=[],
                              origin="instructor" if actor == "instructor" else "ai",
                              layoutBy="author" if content["layout"] else None, **content)
            except ValidationError as exc:
                raise ProblemDetailException(400, "VALIDATION_FAILED", f"New scene: {exc.errors()[0]['msg']}") from exc
            result.insert(min(op.index, len(result)), checked_design(scene.model_dump(), "New scene"))
            touched.append(scene_id)
        elif isinstance(op, DeleteScene):
            if len(result) <= 1:
                raise ProblemDetailException(400, "VALIDATION_FAILED", "The last scene cannot be deleted")
            result.pop(index_of(op.sceneId))
        elif isinstance(op, MoveScene):
            scene = result.pop(index_of(op.sceneId))
            result.insert(min(op.index, len(result)), scene)
            touched.append(op.sceneId)
    return result, touched


class LessonDraftService:
    def __init__(self, db: AsyncSession, client: ServiceClient):
        self.db = db
        self.client = client

    async def _check_request(self, outline: list, language: str, target_minutes: int) -> None:
        if not outline:
            raise ProblemDetailException(400, "VALIDATION_FAILED", "A draft starts from an approved outline of scenes")
        if await lesson_author_disabled(self.db):
            raise ProblemDetailException(403, "CAPABILITY_DISABLED", "AI lesson drafts are switched off")
        if language not in LANGUAGES or not MIN_MINUTES <= target_minutes <= MAX_MINUTES:
            raise ProblemDetailException(400, "VALIDATION_FAILED",
                                         f"Language vi or en, and {MIN_MINUTES} to {MAX_MINUTES} minutes")

    async def _replaceable(self, lesson_id: str) -> LessonDraft | None:
        """The lesson's failed first draft, if any: any other draft stays until an author deletes it (BR-AIC-15)."""
        existing = await self.db.scalar(select(LessonDraft).where(LessonDraft.lesson_id == lesson_id))
        if existing is not None and existing.status != "FAILED":
            raise ProblemDetailException(409, "CONFLICT", "This lesson already has an AI draft")
        return existing

    async def create(self, user: RequestUser, course_id: str, lesson_id: str, brief: str | None, language: str,
                     target_minutes: int, outline: list[dict[str, Any]],
                     layout_hints: dict[str, Any] | None = None, *, model_ref: str | None = None,
                     parent_id: str | None = None) -> LessonDraft:
        """A draft waiting for its first scenes, from the outline the instructor approved (kind, title, seconds per
        scene): the scenes exist from the start, each `pending` until the job has written it. `layout_hints` are the
        course's layout set as the job reads it (`layouts.hints_of`)."""
        await self._check_request(outline, language, target_minutes)
        course = await course_for_editor(self.client, user, course_id)
        lesson = await lesson_in_course(self.client, user, course_id, lesson_id)
        if lesson["lessonType"] not in LESSON_TYPES:
            raise ProblemDetailException(400, "VALIDATION_FAILED", "Only VIDEO and ARTICLE lessons have AI drafts")
        existing = await self._replaceable(lesson_id)
        owner_id = course.get("ownerId") or user.user_id
        # the owner's plan pays (BR-AIC-05): a spent plan is told now, not after a queued job finds no credits
        run_id = str(uuid.uuid4())
        credits = CreditService(self.db)
        if parent_id and owner_id == user.user_id:
            await credits.reserve(owner_id, run_id, settings.LESSON_DRAFT_CREDIT_CAP, commit=False,
                                  hold_for=_duration(len(outline)), parent_id=parent_id)
        else:
            await credits.ensure_draft_balance(owner_id)
        if owner_id != user.user_id and not (model_ref or "").startswith("platform:"):
            model_ref = None
        if existing is not None:
            await self.db.delete(existing)
            await self.db.flush()
        text = (brief or "").strip() or f"{lesson['section']} · {lesson['title']}".strip(" ·")
        stamp = now()
        draft = LessonDraft(id=str(uuid.uuid4()), course_id=course_id, lesson_id=lesson_id,
                            lesson_type=lesson["lessonType"], created_by=user.user_id, owner_id=owner_id,
                            brief=text[:MAX_BRIEF_CHARS], language=language, target_minutes=target_minutes,
                            run_id=run_id, dispatch_pending=True, model_ref=model_ref,
                            status="DRAFTING", scenes=skeleton(outline), layout_hints=layout_hints, version=1, credits=0,
                            created_at=stamp, updated_at=stamp)
        self.db.add(draft)
        await self.db.commit()
        return draft

    async def get(self, user: RequestUser, draft_id: str) -> LessonDraft:
        draft = await self.db.get(LessonDraft, draft_id)
        if draft is None:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Lesson draft not found")
        # every author of the course shares the draft; learning decides who that is
        await course_for_editor(self.client, user, draft.course_id)
        return draft

    async def of_lesson(self, user: RequestUser, course_id: str, lesson_id: str) -> LessonDraft | None:
        await course_for_editor(self.client, user, course_id)
        return await self.db.scalar(select(LessonDraft).where(LessonDraft.course_id == course_id,
                                                              LessonDraft.lesson_id == lesson_id))

    async def of_course(self, user: RequestUser, course_id: str) -> list[LessonDraft]:
        await course_for_editor(self.client, user, course_id)
        rows = await self.db.scalars(select(LessonDraft).where(LessonDraft.course_id == course_id)
                                     .order_by(LessonDraft.updated_at.desc()))
        return list(rows)

    async def patch(self, user: RequestUser, draft_id: str, patch: DraftPatch,
                    actor: Actor = "instructor") -> tuple[LessonDraft, list[str]]:
        await self.get(user, draft_id)
        return await edit(self.db, draft_id, patch, actor, user.user_id)

    async def revisions(self, user: RequestUser, draft_id: str) -> list[LessonDraftRevision]:
        """The kept revisions, newest first."""
        await self.get(user, draft_id)
        rows = await self.db.scalars(select(LessonDraftRevision).where(LessonDraftRevision.draft_id == draft_id)
                                     .order_by(LessonDraftRevision.version.desc()))
        return list(rows)

    async def revision(self, user: RequestUser, draft_id: str, version: int) -> LessonDraftRevision:
        await self.get(user, draft_id)
        row = await self.db.scalar(select(LessonDraftRevision).where(LessonDraftRevision.draft_id == draft_id,
                                                                     LessonDraftRevision.version == version))
        if row is None:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Revision not found")
        return row

    async def restore(self, user: RequestUser, draft_id: str, version: int, current: int) -> LessonDraft:
        await self.get(user, draft_id)
        return await restore(self.db, draft_id, version, current, user.user_id)

    async def remove(self, user: RequestUser, draft_id: str) -> None:
        draft = await self.get(user, draft_id)
        await self.db.delete(draft)
        await self.db.commit()

    async def retry(self, user: RequestUser, draft_id: str,
                    starter: Callable[[str], Awaitable[None]] | None = None) -> LessonDraft:
        """Write a FAILED first draft again from its approved outline; scenes already written stay."""
        draft = await self.get(user, draft_id)
        await self.db.refresh(draft, with_for_update=True)
        if draft.status != "FAILED":
            raise ProblemDetailException(409, "CONFLICT", "Only a draft that failed can be written again")
        await CreditService(self.db).ensure_draft_balance(draft.owner_id)
        # Capture pre-migration failures when they are retried for the first time.
        if draft.error and not await self.db.scalar(select(LessonDraftFailure.id).where(
            LessonDraftFailure.draft_id == draft.id).limit(1)):
            self.db.add(_failure_record(draft))
        draft.status, draft.error, draft.reason, draft.updated_at = "DRAFTING", None, None, now()
        draft.run_id, draft.dispatch_pending = str(uuid.uuid4()), True
        await self.db.commit()
        await dispatch(self.db, draft.id, draft.run_id, starter)
        return draft


def _duration(planned: int) -> timedelta:
    seconds = max(2 * settings.LESSON_DRAFT_DEADLINE_SECONDS, planned * 2 * SCENE_DEADLINE_SECONDS
                  + allowed_for(planned) * ILLUSTRATION_DEADLINE_SECONDS)
    return timedelta(seconds=seconds)


async def dispatch(db: AsyncSession, draft_id: str, run_id: str,
                   starter: Callable[[str], Awaitable[None]] | None = None) -> None:
    from app.lesson_drafts.workflow import start_lesson_draft

    try:
        if starter:
            await starter(draft_id)
        else:
            await start_lesson_draft(draft_id, run_id)
    except Exception:
        # The start may have succeeded remotely. Redeliver the same workflow ID.
        logging.getLogger(__name__).exception("Draft dispatch pending draft=%s", draft_id)
        return
    await db.execute(update(LessonDraft).where(LessonDraft.id == draft_id, LessonDraft.run_id == run_id)
                     .values(dispatch_pending=False))
    await db.commit()


class AgentDraftAccess:
    """What the chat agent may do with drafts: read and edit those of courses the caller may edit."""

    def __init__(self, db: AsyncSession, client: ServiceClient, user: RequestUser,
                 starter: Callable[[str], Awaitable[None]] | None = None, model_ref: str | None = None,
                 parent_id: str | None = None):
        self.service = LessonDraftService(db, client)
        self.db = db
        self.user = user
        self.starter = starter
        self.parent_id = parent_id
        # the model of the conversation that starts a draft: the job writes on the same one
        self.model_ref = model_ref

    async def read(self, course_id: str, lesson_id: str) -> dict[str, Any] | None:
        draft = await self.service.of_lesson(self.user, course_id, lesson_id)
        return view(draft) if draft else None

    async def video_draft_count(self, course_id: str) -> int:
        """How many VIDEO drafts the course has: one right after its first draft was started."""
        rows = await self.db.scalars(select(LessonDraft.id).where(LessonDraft.course_id == course_id,
                                                                  LessonDraft.lesson_type == "VIDEO"))
        return len(list(rows))

    async def start(self, course_id: str, lesson_id: str, title: str, language: str,
                    outline: list[dict[str, Any]], layout_hints: dict[str, Any] | None = None) -> dict[str, Any]:
        """A new draft from an outline the instructor approved; the background job writes it scene by scene.
        `layout_hints`: the course's layout set as the job needs it to pick a slot per scene; the job holds no token."""
        seconds = sum(int(item.get("seconds") or 0) for item in outline)
        minutes = max(MIN_MINUTES, min(MAX_MINUTES, round(seconds / 60) or MIN_MINUTES))
        draft = await self.service.create(self.user, course_id, lesson_id, title, language, minutes, outline,
                                          layout_hints, model_ref=self.model_ref, parent_id=self.parent_id)
        await dispatch(self.db, draft.id, draft.run_id, self.starter)
        return view(draft)

    async def edit(self, draft_id: str, version: int, ops: list[SceneOp]) -> tuple[dict[str, Any], list[str]]:
        await self.service.get(self.user, draft_id)
        draft, touched, before = await edit_tracked(self.db, draft_id, DraftPatch(version=version, ops=ops), "agent",
                                                    self.user.user_id)
        body = view(draft, touched)
        body["sceneChanges"] = scene_changes(before, draft.scenes or [])
        return body, touched

    async def set_layout_set(self, draft_id: str, version: int, layout_set: dict[str, Any] | None) -> dict[str, Any]:
        """The lesson's own layout set replaced (null removes it), as one new version (BR-AIS-29)."""
        await self.service.get(self.user, draft_id)
        draft, _, _ = await edit_tracked(self.db, draft_id, DraftPatch(version=version, layoutSet=layout_set), "agent",
                                         self.user.user_id)
        return view(draft)

    async def scenes_of_course(self, course_id: str) -> list[dict[str, Any]]:
        """The written scenes of the course's drafts: the text a layout set is fitted to."""
        drafts = await self.service.of_course(self.user, course_id)
        return [s for d in drafts for s in (d.scenes or []) if not s.get("pending")][:200]


async def edit(db: AsyncSession, draft_id: str, patch: DraftPatch, actor: Actor,
               actor_id: str) -> tuple[LessonDraft, list[str]]:
    draft, touched, _ = await edit_tracked(db, draft_id, patch, actor, actor_id)
    return draft, touched


async def edit_tracked(db: AsyncSession, draft_id: str, patch: DraftPatch, actor: Actor,
                       actor_id: str) -> tuple[LessonDraft, list[str], list[dict]]:
    """Apply one change under a row lock; a stale `version` is 409 CONFLICT, so the later of two editors reloads.

    Also returns the scenes as they were before the change, for the draft_change card.
    """
    draft = await db.get(LessonDraft, draft_id, with_for_update=True)
    if draft is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Lesson draft not found")
    if draft.status != "OPEN":
        raise ProblemDetailException(409, "CONFLICT", "The first draft is not written yet")
    if patch.version != draft.version:
        raise ProblemDetailException(409, "CONFLICT", "The draft changed since you loaded it; reload it")
    before = copy.deepcopy(draft.scenes or [])
    scenes, touched = apply_ops(draft.scenes or [], patch.ops, actor)
    layout_set = checked_set(patch.layoutSet) if "layoutSet" in patch.model_fields_set else draft.layout_set
    stamp = now()
    if patch.ops:
        db.add(LessonDraftRevision(id=str(uuid.uuid4()), draft_id=draft.id, version=draft.version,
                                   scenes=draft.scenes or [], actor=actor, actor_id=actor_id, created_at=stamp))
        draft.scenes = scenes
    if patch.voice is not None:
        draft.voice = patch.voice or None
    if "layoutSet" in patch.model_fields_set:
        draft.layout_set = layout_set
    draft.version += 1
    draft.updated_at = stamp
    await db.flush()
    await _trim_revisions(db, draft.id)
    await db.commit()
    return draft, touched, before


async def restore(db: AsyncSession, draft_id: str, revision_version: int, current: int, actor_id: str) -> LessonDraft:
    """Bring a kept revision's scenes back as a new version; the scenes it replaces are kept as a revision too."""
    draft = await db.get(LessonDraft, draft_id, with_for_update=True)
    if draft is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Lesson draft not found")
    if draft.status != "OPEN":
        raise ProblemDetailException(409, "CONFLICT", "The first draft is not written yet")
    if current != draft.version:
        raise ProblemDetailException(409, "CONFLICT", "The draft changed since you loaded it; reload it")
    revision = await db.scalar(select(LessonDraftRevision).where(LessonDraftRevision.draft_id == draft_id,
                                                                 LessonDraftRevision.version == revision_version))
    if revision is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Revision not found")
    stamp = now()
    db.add(LessonDraftRevision(id=str(uuid.uuid4()), draft_id=draft.id, version=draft.version,
                               scenes=draft.scenes or [], actor="instructor", actor_id=actor_id, created_at=stamp))
    draft.scenes = copy.deepcopy(revision.scenes)
    draft.version += 1
    draft.updated_at = stamp
    await db.flush()
    await _trim_revisions(db, draft.id)
    await db.commit()
    return draft


def revision_view(revision: LessonDraftRevision) -> dict[str, Any]:
    """A kept version for the version menu; `summary` is null until revisions store one."""
    scenes = revision.scenes or []
    return {"version": revision.version, "actor": revision.actor, "actorId": revision.actor_id, "summary": None,
            "createdAt": revision.created_at.isoformat(), "sceneCount": len(scenes),
            "seconds": sum(int(s.get("seconds") or 0) for s in scenes)}


def summary_view(draft: LessonDraft) -> dict[str, Any]:
    """A draft as the course's tree chips need it: no scenes."""
    scenes = draft.scenes or []
    # progress: scenes written of scenes planned, while a draft is written from an approved outline
    return {"id": draft.id, "lessonId": draft.lesson_id, "lessonType": draft.lesson_type, "status": draft.status,
            "version": draft.version, "sceneCount": len(scenes), "seconds": sum(int(s.get("seconds") or 0) for s in scenes),
            "progress": progress(draft), "updatedAt": draft.updated_at.isoformat()}


def _on_screen(scene: dict) -> str:
    return "\n".join([scene.get("heading") or "", *(scene.get("lines") or [])]).strip()


def _spoken(scene: dict) -> str:
    return (scene.get("narration") or "").strip()


def scene_text(scene: dict) -> str:
    """What the card shows of an added or removed scene: its narration, or its on-screen text when it says nothing."""
    return _spoken(scene) or _on_screen(scene)


def scene_changes(before: list[dict], after: list[dict]) -> list[dict[str, Any]]:
    """Per scene what a change did: updated (before and after), added (after only) or removed (before only).

    Text is the narration; a scene whose narration did not change but whose on-screen text did shows that text.
    A scene that only moved is not listed.
    """
    kept = {s["id"]: s for s in before}
    remaining = {s["id"] for s in after}
    changes: list[dict[str, Any]] = []
    for scene in after:
        old = kept.get(scene["id"])
        if old is None:
            changes.append({"sceneId": scene["id"], "heading": scene["heading"], "after": scene_text(scene)})
        elif any(old.get(key) != scene.get(key) for key in ("kind", "heading", "lines", "code", "columns", "narration")):
            text = _spoken if old.get("narration") != scene.get("narration") else _on_screen
            changes.append({"sceneId": scene["id"], "heading": scene["heading"], "before": text(old),
                            "after": text(scene)})
    changes.extend({"sceneId": s["id"], "heading": s["heading"], "before": scene_text(s)}
                   for s in before if s["id"] not in remaining)
    return changes


def artifact_event(body: dict[str, Any]) -> dict[str, Any]:
    """The `artifact` card of a draft from its view: the lesson's title scene (else the brief) names it."""
    scenes = body["scenes"]
    title = next((s["heading"] for s in scenes if s["kind"] == "title"), None) or body["brief"][:120]
    return {"kind": "lesson_draft", "draftId": body["id"], "lessonId": body["lessonId"], "title": title,
            "status": body["status"], "version": body["version"], "sceneCount": len(scenes),
            "seconds": body["seconds"]}


async def _trim_revisions(db: AsyncSession, draft_id: str) -> None:
    kept = select(LessonDraftRevision.id).where(LessonDraftRevision.draft_id == draft_id) \
        .order_by(LessonDraftRevision.version.desc()).limit(KEPT_REVISIONS)
    await db.execute(delete(LessonDraftRevision).where(LessonDraftRevision.draft_id == draft_id,
                                                       LessonDraftRevision.id.not_in(kept.scalar_subquery())))


async def drop_for_lesson(db: AsyncSession, lesson_id: str) -> bool:
    """The lesson was deleted in learning: its draft goes with it (BR-AIC-21)."""
    result = await db.execute(delete(LessonDraft).where(LessonDraft.lesson_id == lesson_id))
    await db.commit()
    return bool(result.rowcount)


async def _passages(db: AsyncSession, draft: LessonDraft,
                    search: Callable[..., Any] | None) -> list[Passage]:
    """The course materials closest to the brief; none when the course has none or search is down (UC-AIC-01 1a)."""
    # an outlined draft searches with its scene headings too: they name what each scene needs
    headings = " ".join(str(s.get("heading") or "") for s in draft.scenes or [])
    query = f"{draft.brief} {headings}".strip()[:1000]
    try:
        if search is not None:
            found = await search(query, draft.course_id)
        else:
            found = await KnowledgeService(db).search(query, "MATERIAL", PASSAGES, draft.course_id)
    except EmbeddingError:
        return []
    return [Passage(f"P{i + 1}", p.document_id.removeprefix("material:"), p.title, p.content)
            for i, p in enumerate(found[:PASSAGES])]


def _failure_record(draft: LessonDraft) -> LessonDraftFailure:
    number = next((i for i, scene in enumerate(draft.scenes or [], 1) if scene.get("pending")), None)
    return LessonDraftFailure(id=str(uuid.uuid4()), draft_id=draft.id, scene_number=number,
                              error=draft.error, reason=draft.reason, created_at=draft.updated_at)


async def _current_run(db: AsyncSession, draft: LessonDraft) -> bool:
    # A late worker cannot overwrite a timeout, deletion or newer retry.
    return bool(await db.scalar(select(LessonDraft.id).where(
        LessonDraft.id == draft.id, LessonDraft.status == "DRAFTING", LessonDraft.run_id == draft.run_id
    ).with_for_update()))


async def _fail(db: AsyncSession, draft: LessonDraft, error: str, reason: str | None = None) -> None:
    if not await _current_run(db, draft):
        return
    if draft.run_id:
        await CreditService(db).settle(draft.run_id, 0, commit=False)
    draft.dispatch_pending = False
    draft.status, draft.error, draft.reason, draft.updated_at = "FAILED", error[:60], reason, now()
    failure = _failure_record(draft)
    db.add(failure)
    logging.getLogger(__name__).warning("Draft failed draft=%s scene=%s error=%s reason=%r",
                                        draft.id, failure.scene_number, draft.error, (reason or "")[:500])
    await db.commit()


async def _refuse_start(db: AsyncSession, draft: LessonDraft) -> str | None:
    """Why this run writes nothing, decided before any credit is held."""
    if await lesson_author_disabled(db):
        await _fail(db, draft, "CAPABILITY_DISABLED", "AI lesson drafts are switched off")
        return "stopped"
    if not draft.scenes:
        await _fail(db, draft, "VALIDATION_FAILED", "The draft has no approved outline to write from")
        return "failed"
    return None


async def _hold_credits(db: AsyncSession, draft: LessonDraft, hold: JobHold, own_key: bool) -> bool:
    """Takes over the run's reservation or makes one; False when the one made for it is no longer held."""
    duration = _duration(len(draft.scenes))
    reserved = await db.get(CreditReservation, draft.run_id, with_for_update=True) if draft.run_id else None
    if own_key:
        if reserved:
            await hold.credits.settle(reserved.id, 0, commit=False)
        await db.commit()
    elif reserved:
        if reserved.status != "RESERVED" or reserved.user_id != draft.owner_id:
            return False
        hold.reservation = reserved.id
        reserved.expires_at = now() + duration
        draft.updated_at = now()
        await db.commit()
    elif draft.run_id:
        hold.reservation = draft.run_id
        await hold.credits.reserve(draft.owner_id, draft.run_id, settings.LESSON_DRAFT_CREDIT_CAP, hold_for=duration)
    else:
        await hold.reserve(draft.owner_id, settings.LESSON_DRAFT_CREDIT_CAP, duration)
    return True


async def _write_held(db: AsyncSession, draft: LessonDraft, passages: list[Passage], resolved, usage: RunUsage,
                      hold: JobHold) -> str | None:
    """Writes the scenes under the held credits; the job's outcome when it could not, else None."""
    draft_id, active_run = draft.id, draft.run_id
    try:
        failure = await _write_outlined(db, draft, passages, resolved.model, usage)
    except ModelAPIError as exc:
        if not active_run:
            await hold.settle(None)
        refusal = await key_refusal(db, resolved, exc)
        if refusal is None:
            raise
        # the owner's key or account: the scenes already written stay, the draft says why it stopped
        current = await db.get(LessonDraft, draft_id)
        if current and current.run_id == active_run:
            await _fail(db, current, *refusal)
        return "failed"
    except Exception:
        if not active_run:
            await hold.settle(None)
        raise
    if not failure:
        return None
    # a failed draft is not charged (UC-AIC-01 2b)
    if not active_run:
        await hold.settle(None)
    await _fail(db, draft, *failure)
    return "failed"


async def _charge(db: AsyncSession, draft: LessonDraft, hold: JobHold, usage: RunUsage) -> bool:
    if not hold.reservation:
        return True
    active = await db.get(CreditReservation, hold.reservation, with_for_update=True, populate_existing=True)
    if not active or active.status != "RESERVED":
        return False
    draft.credits = await hold.credits.settle(hold.reservation, hold.used(usage), commit=False)
    return True


async def produce_first_draft(sessions: async_sessionmaker[AsyncSession], draft_id: str,
                              model_resolver: Callable[[], Model] = lesson_model,
                              search: Callable[..., Any] | None = None, *, run_id: str | None = None) -> str:
    """Hold the owner's credits, write the scenes, charge what the model used, open the draft. Safe to run again."""
    async with sessions() as db:
        draft = await db.get(LessonDraft, draft_id)
        if draft is None or draft.status != "DRAFTING" or (run_id and (draft.run_id or "legacy") != run_id):
            return "skipped"
        if refused := await _refuse_start(db, draft):
            return refused
        passages = await _passages(db, draft, search)
        try:
            resolved = await _draft_model(db, draft, model_resolver)
            if not await _current_run(db, draft):
                return "skipped"
            hold = JobHold(CreditService(db), resolved)
            if not await _hold_credits(db, draft, hold, resolved.own_key):
                await _fail(db, draft, "RESERVATION_EXPIRED", "Credit reservation expired. Retry the draft.")
                return "failed"
        except ProblemDetailException as exc:
            await _fail(db, draft, exc.code, exc.detail)
            return "stopped"
        usage = RunUsage()
        if outcome := await _write_held(db, draft, passages, resolved, usage, hold):
            return outcome
        if not await _current_run(db, draft):
            return "skipped"
        if not await _charge(db, draft, hold, usage):
            await _fail(db, draft, "RESERVATION_EXPIRED", "Credit reservation expired. Retry the draft.")
            return "failed"
        draft.dispatch_pending = False
        draft.model = resolved.name[:120]
        draft.status, draft.error, draft.reason, draft.version, draft.updated_at = "OPEN", None, None, 2, now()
        await db.commit()
        return "open"


def skeleton(outline: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """The approved outline as scenes still to be written: kind, heading and planned length, no words yet."""
    return [{"id": f"s{i + 1}", "kind": item["kind"], "heading": str(item["title"])[:160], "lines": [], "code": None,
             "columns": None, "narration": "", "seconds": int(item.get("seconds") or 0), "sources": [], "origin": "ai",
             "pending": True, **({"materialsOnly": True} if item.get("materialsOnly") else {})}
            for i, item in enumerate(outline[:MAX_SCENES])]


def progress(draft: LessonDraft) -> dict[str, int] | None:
    """Scenes written of scenes planned while the first draft is being written from an outline; None otherwise."""
    scenes = draft.scenes or []
    if draft.status != "DRAFTING" or not scenes:
        return None
    return {"done": sum(1 for s in scenes if not s.get("pending")), "total": len(scenes)}


async def _draft_model(db: AsyncSession, draft: LessonDraft, model_resolver: Callable[[], Model]) -> Resolved:
    """The draft's chosen model for its owner. Auto stays on LESSON_DRAFT_MODEL when that override is configured."""
    if draft.model_ref in (None, AUTO) and settings.LESSON_DRAFT_MODEL:
        model = model_resolver()
        return Resolved(model, None, getattr(model, "model_name", "unknown"), Choice(AUTO, None, CREDITS))
    return await ModelCatalog(db).resolve(draft.owner_id, draft.model_ref, ModelTier.DEFAULT, lambda _tier: model_resolver())


async def _illustrate(written: dict, idea, options: dict, left: int, model: Model, usage: RunUsage) -> int:
    """Adds the drawing and settles the scene's page; returns the illustrations still allowed."""
    drawing = await illustrated(idea, written, model, usage) if idea and left > 0 else None
    if drawing:
        written["illustration"] = drawing
        left -= 1
    written["layout"] = settle_slot(written["layout"], options[written["kind"]], drawing is not None)
    return left


async def _write_outlined(db: AsyncSession, draft: LessonDraft, passages: list[Passage], model: Model,
                          usage: RunUsage) -> tuple[str, str] | None:
    """Write each pending scene in order and save it at once, so the author watches the draft fill and a restarted
    job resumes at the first scene still pending. Each scene takes the page slot the model picked among the applicable
    variants (BR-AIS-30), and a scene it marked gets an illustration while the lesson's allowance lasts (BR-AIS-31).
    Returns (error, reason) when a scene cannot be written."""
    previous_failure = await db.scalar(
        select(LessonDraftFailure).where(LessonDraftFailure.draft_id == draft.id,
                                         LessonDraftFailure.error == "VALIDATION_FAILED")
        .order_by(LessonDraftFailure.created_at.desc()).limit(1)
    )
    outline = [dict(scene) for scene in draft.scenes]
    options = applicable(draft.layout_set, draft.layout_hints)
    left = allowed_for(len(outline)) - sum(1 for scene in outline if scene.get("illustration"))
    for index, target in enumerate(outline):
        if not target.get("pending"):
            continue
        previous = (outline[index - 1].get("narration") or "") if index else ""
        try:
            # write_scene owns the shared deadline so a timed-out rewrite can keep a usable scene.
            scene, problems, idea = await write_scene(
                draft.brief, draft.language, draft.lesson_type, outline, index, previous, passages, model, usage,
                SCENE_DEADLINE_SECONDS, options[target["kind"]], max(left, 0),
                previous_failure=_failure_of(previous_failure, index + 1))
        except TimeoutError:
            return "TIMEOUT", f"The model took too long on scene {index + 1}"
        if scene is None:
            return "VALIDATION_FAILED", f"Scene {index + 1}: " + "; ".join(problems[:6])
        written = scene.model_dump()
        left = await _illustrate(written, idea, options, left, model, usage)
        if not await _current_run(db, draft):
            return "INTERRUPTED", "This run is no longer active"
        outline[index] = written
        draft.scenes = [dict(s) for s in outline]
        draft.updated_at = now()
        await db.commit()
    return None


def _failure_of(failure: LessonDraftFailure | None, scene_number: int) -> str | None:
    return failure.reason if failure and failure.scene_number == scene_number else None


async def illustrated(idea: str, scene: dict[str, Any], model: Model, usage: RunUsage) -> dict[str, Any] | None:
    """The drawing for a marked scene, or None: a drawing that fails the check, or takes too long, is dropped and the
    draft goes on (BR-AIS-31). A refused key still stops the draft: that error is not caught here."""
    try:
        with anyio.fail_after(ILLUSTRATION_DEADLINE_SECONDS):
            drawing, _ = await draw(idea, scene, model, usage)
    except TimeoutError:
        return None
    return drawing


async def finish(sessions: async_sessionmaker[AsyncSession], draft_id: str, error: str, run_id: str | None = None) -> None:
    """The job ended in an exception: a draft still being written is FAILED, so the workspace stops waiting."""
    async with sessions() as db:
        draft = await db.get(LessonDraft, draft_id)
        if draft is not None and draft.status == "DRAFTING" and (not run_id or (draft.run_id or "legacy") == run_id):
            # _fail logs the exception code, reason and first pending scene in one warning.
            await _fail(db, draft, error, "The draft could not be written; try again")
        else:
            logging.getLogger(__name__).warning("Draft finish ignored draft=%s error=%s status=%s",
                                                draft_id, error, draft.status if draft else "removed")


def view(draft: LessonDraft, changed: list[str] | None = None) -> dict[str, Any]:
    """The web's LessonDraft. `changed` lists the scenes the last agent change touched (the agent mark)."""
    scenes = draft.scenes or []
    return {
        "id": draft.id, "courseId": draft.course_id, "lessonId": draft.lesson_id, "lessonType": draft.lesson_type,
        "status": draft.status, "brief": draft.brief, "language": draft.language,
        "targetMinutes": draft.target_minutes, "voice": draft.voice, "layoutSet": draft.layout_set,
        "version": draft.version, "scenes": scenes,
        "seconds": sum(int(s.get("seconds") or 0) for s in scenes),
        "unsourcedCount": sum(1 for s in scenes if unsourced(s) and not s.get("pending")), "changed": changed or [],
        "progress": progress(draft),
        "error": draft.error, "reason": draft.reason, "createdBy": draft.created_by,
        "createdAt": draft.created_at.isoformat(), "updatedAt": draft.updated_at.isoformat(),
    }
