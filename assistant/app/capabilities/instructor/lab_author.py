"""A lab asked for in chat: written by the lab writers, saved through learning only once the instructor approves it."""

import json
import uuid
from typing import Any, Literal

from pydantic import BaseModel, Field, model_validator
from pydantic_ai import FunctionToolset, ModelRetry, RunContext, Tool

from app.actions.types import ActionType, ApproverRule, action_types, change
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, RiskTier, registry
from app.capabilities.instructor.common import (
    course_on_screen,
    editor_course,
    editor_curriculum,
    learning_get_draft_curriculum,
    materials_search,
)
from app.capabilities.instructor.course_author import _cannot_edit
from app.capabilities.instructor.lesson_content import learning_read_lesson
from app.core.database import SessionLocal
from app.lab_drafts.catalog import IMAGES, RUNTIMES, STACKS
from app.lab_drafts.service import (MAX_ERROR_CHARS, MAX_FIX_DRAFT_CHARS, MAX_PROBLEMS_SHOWN, MAX_PROMPT_CHARS,
                                    _keep_recipe, _passages, _sources, write_draft)
from app.tools.course import editable_or_published
from app.tools.http import LEARNING, ServiceClient, ToolHttpError


LAB_WRITE = "lab.write"
LAB_AUTHOR_CAPABILITY = "instructor.lab_author"
# one model call of a writer that answers with several files; the turn's deadline covers a retry
WRITER_TIMEOUT_SECONDS = 180.0
# stamped by learning, never part of a save
SERVER_FIELDS = ("lessonId", "contentHash", "draftHash", "updatedAt", "grading")

Kind = Literal["CODE", "PROJECT", "ENVIRONMENT"]


def _lab_path(course_id: str, lesson_id: str) -> str:
    return f"/api/v1/courses/{course_id}/lessons/{lesson_id}/lab"


async def _lab(client: ServiceClient, token: str, course_id: str, lesson_id: str) -> dict[str, Any] | None:
    """The lab draft of the lesson, or None when the lesson has none yet."""
    try:
        found = await client.request(LEARNING, "GET", _lab_path(course_id, lesson_id), token)
    except ToolHttpError as exc:
        if exc.status != 404:
            raise
        return None
    return (found or {}).get("draft")


def _hash(draft: dict[str, Any] | None) -> str | None:
    return (draft or {}).get("draftHash") or (draft or {}).get("contentHash")


def _content(draft: dict[str, Any]) -> dict[str, Any]:
    return {k: v for k, v in draft.items() if k not in SERVER_FIELDS}


def _without_ids(value: Any) -> Any:
    """A draft without the ids, which a second merge would number again."""
    if isinstance(value, dict):
        return {k: _without_ids(v) for k, v in value.items() if k != "id"}
    return [_without_ids(v) for v in value] if isinstance(value, list) else value


def _written_lab(draft: dict[str, Any] | None) -> bool:
    return bool(((draft or {}).get("statement") or "").strip())


def _take_code(body: dict[str, Any], proposal: dict[str, Any], runtime_id: str | None) -> None:
    mode = proposal.get("mode") or body.get("mode")
    body.update(mode=mode, signature=proposal.get("signature"), referenceRuntimeId=runtime_id)
    if mode == "FUNCTION":
        body["comparator"] = "VALUE"
    elif body.get("comparator") in (None, "VALUE"):
        body["comparator"] = "TOKENS"
    body["languages"] = [{"runtimeId": runtime_id, "starterCode": "", "starterEdited": False,
                          "solutionCode": proposal["solutionCode"]},
                         *(l for l in body.get("languages") or [] if l.get("runtimeId") != runtime_id)]
    body["cases"] = [{"id": str(uuid.uuid4()), "name": c.get("name") or None, "input": c["input"], "expected": None,
                      "visible": bool(c.get("visible")), "weight": 1, "expectedLocked": False}
                     for c in proposal["cases"]]


def _take_project(body: dict[str, Any], proposal: dict[str, Any]) -> None:
    sent = {f["path"] for f in proposal["files"]}
    body["files"] = [
        *(f for f in body.get("files") or [] if f.get("role") == "STACK" and f["path"] not in sent),
        *({"path": f["path"], "role": f["role"], "solution": f["solution"],
           "starter": f["solution"] if f["role"] == "EDITABLE" else None, "starterEdited": False}
          for f in proposal["files"]),
    ]


def merged(draft: dict[str, Any], kind: str, proposal: dict[str, Any], runtime_id: str | None) -> dict[str, Any]:
    """The lab's draft with the proposal taken; every setting the proposal does not speak of stays."""
    body = _content(draft)
    body["statement"] = proposal["statement"]
    body["hints"] = proposal.get("hints") or body.get("hints") or []
    if kind == "CODE":
        _take_code(body, proposal, runtime_id)
        return body
    body["estimatedMinutes"] = proposal.get("estimatedMinutes") or body.get("estimatedMinutes")
    if kind == "PROJECT":
        _take_project(body, proposal)
        return body
    body.update(profile="STANDARD", setupScript="", recipe=proposal["recipe"],
                steps=[{**s, "id": s.get("id") or str(uuid.uuid4()), "hints": s.get("hints") or []}
                       for s in proposal["steps"]])
    return body


class LabWrite(BaseModel):
    courseId: str = Field(min_length=1, max_length=64)
    # an existing lab lesson, or None for a new one titled lessonTitle in sectionId
    lessonId: str | None = Field(default=None, min_length=1, max_length=64)
    sectionId: str | None = Field(default=None, min_length=1, max_length=64)
    lessonTitle: str = Field(default="", max_length=200)
    kind: Kind
    runtimeId: str | None = None
    mode: str | None = None
    stackId: str | None = None
    imageId: str | None = None
    proposal: dict[str, Any]
    sources: list[dict[str, Any]] = Field(default_factory=list)
    # the draft's hash when the proposal was made; a lab edited since is not overwritten
    base: str | None = None
    replaces: bool = False

    @model_validator(mode="after")
    def _target(self):
        if self.lessonId is None and not (self.sectionId and self.lessonTitle.strip()):
            raise ValueError("A new lab lesson needs sectionId and lessonTitle.")
        return self


def _new_lab_target(sections: list, section: str, lesson_title: str) -> dict[str, Any]:
    if section not in {s.get("id") for s in sections}:
        raise ModelRetry("No chapter with that id: read the curriculum.")
    return {"lessonId": None, "sectionId": section, "lessonTitle": lesson_title.strip()[:200]}


def _existing_lab(sections: list, chosen: str) -> dict[str, Any]:
    lessons = {l.get("id"): l for s in sections for l in s.get("lessons") or []}
    lesson = lessons.get(chosen)
    if lesson is None or lesson.get("lessonType") != "LAB":
        raise ModelRetry("That is not a lab lesson of this course: read the curriculum.")
    return {"lessonId": chosen, "sectionId": None, "lessonTitle": (lesson.get("title") or "")[:200]}


def _code_setup(draft: dict[str, Any], runtime_id: str, mode: str) -> tuple[str, str, str, str]:
    runtime = runtime_id or draft.get("referenceRuntimeId") or ""
    mode = mode or draft.get("mode") or "FUNCTION"
    if runtime not in RUNTIMES:
        raise ModelRetry(f"runtime_id must be one of {', '.join(RUNTIMES)}; ask the instructor if they did not say.")
    if mode == "FUNCTION" and not RUNTIMES[runtime].function_capable:
        mode = "PROGRAM"
    return runtime, mode, "", ""


def _setup(kind: str, draft: dict[str, Any], runtime_id: str, mode: str, stack_id: str,
           image_id: str) -> tuple[str, str, str, str]:
    """(runtime, mode, stack, image) of the lab: what was asked, else what it already has."""
    if kind == "CODE":
        return _code_setup(draft, runtime_id, mode)
    if kind == "PROJECT":
        stack = stack_id or draft.get("stackId") or ""
        if stack not in STACKS:
            raise ModelRetry(f"stack_id must be one of {', '.join(STACKS)}; ask the instructor if unsure.")
        return "", "", stack, ""
    image = image_id or draft.get("imageId") or ""
    if image not in IMAGES:
        raise ModelRetry(f"image_id must be one of {', '.join(IMAGES)}; ask the instructor if unsure.")
    return "", "", "", image


def _cannot_change_kind(draft: dict[str, Any] | None, kind: str) -> dict[str, Any] | None:
    if not draft or draft.get("kind", "CODE") == kind or not _written_lab(draft):
        return None
    return {"error": f"This lesson already holds a {draft.get('kind', 'CODE')} lab, which cannot become a {kind} "
                     "lab. Offer to fix or rewrite it as it is, or to create a new lab lesson."}


def _fix_of(draft: dict[str, Any] | None, errors: str) -> tuple[dict | None, dict[str, Any] | None]:
    """What the writer is to repair, or why the lab cannot be repaired."""
    if not errors:
        return None, None
    if not _written_lab(draft):
        raise ModelRetry("There is no lab to fix in that lesson.")
    if len(json.dumps(draft, ensure_ascii=False)) > MAX_FIX_DRAFT_CHARS:
        return None, {"error": "The lab is too large to fix in one go; ask which part to rewrite."}
    return {"draft": _content(draft), "errors": errors}, None


async def _editable_sections(ctx: RunContext[AgentDeps], course_id: str) -> tuple[list, dict[str, Any] | None]:
    """The course's chapters, or why the instructor cannot write into them."""
    course = await editor_course(ctx, course_id)
    refused = course if "error" in course else _cannot_edit(course)
    if refused:
        return [], refused
    curriculum = await editor_curriculum(ctx, course_id)
    if "error" in curriculum:
        return [], curriculum
    return curriculum.get("sections") or [], None


async def lab_propose(ctx: RunContext[AgentDeps], kind: Kind, description: str, lesson_id: str = "",
                      section_id: str = "", lesson_title: str = "", runtime_id: str = "", mode: str = "",
                      stack_id: str = "", image_id: str = "", check_errors: str = "") -> dict[str, Any]:
    """Write one lab and put it on an approval card. Nothing is created or saved until the instructor approves.

    Args:
        kind: CODE (one function or program), PROJECT (several files with tests) or ENVIRONMENT (a Linux machine).
        description: What the lab is about and what it must cover, in the instructor's words and language.
        lesson_id: The existing lab lesson to write into; leave empty for a new one.
        section_id: The chapter for a new lab lesson.
        lesson_title: The title of that new lab lesson.
        runtime_id: CODE only, such as python-3.12; keeps the lab's language when empty.
        mode: CODE only, FUNCTION or PROGRAM.
        stack_id: PROJECT only, the stack; keeps the lab's when empty.
        image_id: ENVIRONMENT only, the machine image; keeps the lab's when empty.
        check_errors: The errors of the lab's last check, when the instructor asks to fix them.
    """
    if ctx.deps.lab_proposed:
        return {"error": "A lab card is already on screen for this message. One lab per request."}
    course_id = course_on_screen(ctx)
    description, errors = description.strip()[:MAX_PROMPT_CHARS], check_errors.strip()[:MAX_ERROR_CHARS]
    if not description:
        raise ModelRetry("Give a description of the lab.")
    chosen, section = lesson_id.strip(), section_id.strip()
    if not chosen and not (section and lesson_title.strip()):
        raise ModelRetry("Say which lesson: lesson_id for an existing lab, or section_id and lesson_title for a new "
                         "one. When the instructor did not say, ask them and stop.")
    sections, refused = await _editable_sections(ctx, course_id)
    if refused:
        return refused
    target = _existing_lab(sections, chosen) if chosen else _new_lab_target(sections, section, lesson_title)
    draft = None
    if chosen:
        try:
            draft = await _lab(ctx.deps.client, ctx.deps.user.token, course_id, chosen)
        except ToolHttpError as exc:
            return {"error": exc.for_model()}
    refused = _cannot_change_kind(draft, kind)
    if refused:
        return refused
    setup = _setup(kind, draft or {}, runtime_id, mode, stack_id, image_id)
    fix, refused = _fix_of(draft, errors)
    if refused:
        return refused
    return await _write_and_propose(ctx, course_id, target, kind, description, setup, draft, fix)


async def _write_and_propose(ctx: RunContext[AgentDeps], course_id: str, target: dict[str, Any], kind: Kind,
                             description: str, setup: tuple[str, str, str, str], draft: dict[str, Any] | None,
                             fix: dict[str, Any] | None) -> dict[str, Any]:
    """Has the lab written from the course's materials and puts it on the approval card."""
    runtime, mode, stack, image = (value or None for value in setup)
    passages = await _passages(SessionLocal, description, course_id, None)
    proposal, problems = await write_draft(
        description, mode, runtime, ctx.model, ctx.usage, kind=kind, stack_id=stack,
        image_id=image, passages=passages, fix=fix, timeout=WRITER_TIMEOUT_SECONDS)
    if proposal is None:
        return {"error": "The lab could not be written correctly this time: "
                         f"{'; '.join(problems[:MAX_PROBLEMS_SHOWN])}. Tell the instructor plainly, in their words, "
                         "and offer to try again."}
    if fix and kind == "ENVIRONMENT":
        _keep_recipe(proposal, fix["draft"])
    proposed = await ctx.deps.propose(LAB_WRITE, {
        "courseId": course_id, **target, "kind": kind, "runtimeId": runtime, "mode": mode,
        "stackId": stack, "imageId": image, "proposal": proposal, "sources": _sources(passages),
        "base": _hash(draft), "replaces": _written_lab(draft)})
    ctx.deps.lab_proposed = "error" not in proposed
    return proposed


async def _empty_lab_lesson(payload: LabWrite, token: str, client: ServiceClient) -> str | None:
    """A lab lesson an earlier, interrupted write created: same chapter and title, nothing written in it."""
    curriculum = await editable_or_published(client, token, payload.courseId, "/curriculum")
    title = payload.lessonTitle.strip().casefold()
    same = [lesson for section in curriculum.get("sections") or [] if section.get("id") == payload.sectionId
            for lesson in section.get("lessons") or []
            if lesson.get("lessonType") == "LAB" and (lesson.get("title") or "").strip().casefold() == title]
    for lesson in same:
        if not _written_lab(await _lab(client, token, payload.courseId, lesson["id"])):
            return lesson["id"]
    return None


async def _write(payload: LabWrite, idempotency_key: str, token: str, client: ServiceClient) -> dict[str, Any]:
    """The lesson and its lab when missing, then the whole draft saved without starting a check."""
    lesson_id, created = payload.lessonId, False
    if lesson_id is None:
        lesson_id = await _empty_lab_lesson(payload, token, client)
    if lesson_id is None:
        made = await client.request(
            LEARNING, "POST", f"/api/v1/courses/{payload.courseId}/sections/{payload.sectionId}/lessons", token,
            json={"title": payload.lessonTitle.strip(), "duration": 0, "lessonType": "LAB", "isPreview": False,
                  "prerequisiteIds": [], "aiAssisted": True},
            idempotency_key=f"{idempotency_key}:lesson")
        lesson_id, created = made["id"], True
    path = _lab_path(payload.courseId, lesson_id)
    draft = await _lab(client, token, payload.courseId, lesson_id)
    if draft is None:
        start = ({"mode": payload.mode} if payload.kind == "CODE" else
                 {"kind": payload.kind, "stackId": payload.stackId, "imageId": payload.imageId})
        await client.request(LEARNING, "POST", path, token,
                             json={k: v for k, v in start.items() if v is not None},
                             idempotency_key=f"{idempotency_key}:lab")
        draft = await _lab(client, token, payload.courseId, lesson_id)
    body = merged(draft, payload.kind, payload.proposal, payload.runtimeId)
    if payload.base is not None and _hash(draft) != payload.base:
        # a repeated approval finds its own write there; anything else is someone's later edit
        if _without_ids(body) == _without_ids(_content(draft)):
            return _written(payload, lesson_id, created)
        raise ToolHttpError(409, "EDIT_CONFLICT",
                            "The lab was changed after this card was made. Ask CozX again for a fresh proposal.", False)
    await client.request(LEARNING, "PUT", path, token, params={"check": "false"}, json=body,
                         headers={"If-Match": draft["draftHash"]} if draft.get("draftHash") else None)
    return _written(payload, lesson_id, created)


def _written(payload: LabWrite, lesson_id: str, created: bool) -> dict[str, Any]:
    return {"courseId": payload.courseId, "lessonId": lesson_id, "lessonTitle": payload.lessonTitle,
            "kind": payload.kind, "createdLesson": created}


action_types.register(ActionType(
    id=LAB_WRITE, target_service="learning", payload_model=LabWrite, approver_rule=ApproverRule.SELF,
    preview=lambda p: {**p.proposal, "lessonTitle": p.lessonTitle, "newLesson": p.lessonId is None,
                       "replaces": p.replaces, "kind": p.kind, "runtimeId": p.runtimeId, "mode": p.mode,
                       "stackId": p.stackId, "imageId": p.imageId, "sources": p.sources},
    execute=_write, supersede_group="lab_write",
    changes=lambda payload, result: [change("course", payload["courseId"], "updated", [result["lessonId"]])],
))


toolset = FunctionToolset([learning_get_draft_curriculum, learning_read_lesson, materials_search,
                           Tool(lab_propose, sequential=True)],
                          id=LAB_AUTHOR_CAPABILITY)

lab_author = registry.register(
    Capability(
        id=LAB_AUTHOR_CAPABILITY,
        persona=Persona.INSTRUCTOR,
        title="Write and fix a lab",
        description="Write a coding, project or Linux machine lab, into a lab lesson or a new one, or fix a lab whose "
                    "check failed. The instructor approves it on a card.",
        instructions=(
            "One lab per request. Which lesson: the request decides, not the screen. 'This lab' or 'this lesson' means "
            "the lab open in the editor; a named lesson means that one; a new or another lab means a new lesson. When "
            "the request does not say which, ask (the open lesson, another one, or a new one in which chapter) and "
            "stop, even with a lab open. A name that matches no lesson or several is asked about, never guessed. Which "
            "kind: keep the kind of an existing lab; for a new one take what they ask, else ask between CODE, PROJECT "
            "and a Linux machine (ENVIRONMENT), with the language, stack or machine. learning_read_lesson gives an "
            "existing lab's kind. A request that names its topic is enough to write: do not ask what else to put in. "
            "Then call lab_propose once; it "
            "takes about a minute and reads the course materials itself. To fix a failed check, pass the errors the "
            "instructor sent as check_errors, unchanged. The card is where the instructor reads and approves it: say "
            "in two or three lines what it holds, do not repeat the files or scripts, never say it was saved before "
            "approval, and after approval remind them to run the check. Answer in the instructor's language."
        ),
        toolset=toolset,
        placements=frozenset({Placement.INSTRUCTOR_COURSE.value}),
        action_types=frozenset({LAB_WRITE}),
        risk=RiskTier.MEDIUM,
        eval_suite="evals/capabilities/instructor_lab_author",
        deadline_seconds=420.0,
    )
)
