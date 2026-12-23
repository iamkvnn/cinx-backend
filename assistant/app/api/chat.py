from fastapi import APIRouter, Depends, Header, Query, Response
from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior
from fastapi.responses import StreamingResponse
from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.persona import Placement, resolve_persona
from app.agent.registry import Persona, registry
from app.api.sse import sse
from app.billing.credits import CreditService
from app.billing.entities import CreditReservation
from app.core.config import settings
from app.core.database import SessionLocal, get_db
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.lesson_drafts.entities import LessonDraft
from app.lesson_drafts.service import progress
from app.security.auth import RequestUser, current_user
from app.actions.entities import PendingAction
from app.sessions.access import OBJECT_FIELDS, require_access
from app.sessions.chat import ChatRequest, ChatService, compaction_view
from app.sessions.entities import AgentSession, AgentTurn, AgentTurnEvent
from app.sessions.runner import TurnRunner


# an event stream is never cached or held back by a proxy: each step reaches the page as it happens
SSE_HEADERS = {"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}

router = APIRouter(prefix="/api/v1/assistant", tags=["assistant"])
chat_service = ChatService(SessionLocal)
turn_runner = TurnRunner(SessionLocal, chat_service)
# the events a conversation's history redraws; the rest only matter while the turn streams
REPLAYED = {"source_window", "material_sources", "plan", "action_required", "lesson_suggestion", "link", "changed",
            "question", "outline", "todo", "artifact", "draft_change", "permission",
            "question_answered", "outline_approved", "style_options", "style_changed"}


def _history_event(name: str, data: dict) -> dict:
    # Never replay raw tool arguments to the client.
    if name == "tool_start":
        data = {**data, "input": {}}
    elif name == "action_required" and data.get("pendingAction"):
        data = {**data, "pendingAction": dict(data["pendingAction"])}
    return {"event": name, "data": data}


async def _refresh_actions(db, session, events):
    cards = [e["data"]["pendingAction"] for e in events
             if e["event"] == "action_required" and e["data"].get("pendingAction")]
    if not cards:
        return []
    actions = {a.id: a for a in await db.scalars(select(PendingAction).where(
        PendingAction.id.in_({card.get("id") for card in cards}), PendingAction.session_id == session.id,
        PendingAction.actor_user_id == session.user_id
    ))}
    for card in cards:
        action = actions.get(card.get("id"))
        if action:
            card.update(status=action.status, version=action.version, preview=action.preview)
        else:
            card["status"] = "EXPIRED"
    return list(actions.values())


def _any_persona(user: RequestUser) -> None:
    if not any(user.has(persona.permission) for persona in Persona):
        raise ProblemDetailException(403, "FORBIDDEN", "The assistant is not available to this account")


@router.post("/chat", response_class=StreamingResponse)
async def chat(
    request: ChatRequest,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
    idempotency_key: str | None = Header(default=None, alias="Idempotency-Key"),
):
    """Start one agent turn and stream it as server-sent events; it runs on if the client leaves."""
    if not idempotency_key or not idempotency_key.strip() or len(idempotency_key) > 120:
        raise ProblemDetailException(400, "VALIDATION_FAILED", "Idempotency-Key is required (at most 120 characters)")
    if not request.clientRequestId:
        raise ProblemDetailException(400, "VALIDATION_FAILED", "clientRequestId is required")
    prepared = await chat_service.prepare(db, user, request, idempotency_key.strip())
    if not prepared.follow_existing:
        turn_runner.start(user, prepared)
    # Tailing uses separate short-lived sessions. Release the request connection now.
    await db.close()
    headers = {**SSE_HEADERS, "Idempotent-Replayed": "true"} if prepared.follow_existing else SSE_HEADERS
    return StreamingResponse(sse(turn_runner.tail(prepared.turn_id), turn_id=prepared.turn_id),
                             media_type="text/event-stream", headers=headers)


@router.get("/turns/{turn_id}/events", response_class=StreamingResponse)
async def turn_events(
    turn_id: str,
    after: int = Query(default=-1, ge=-1),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """The turn's events after `after` (its last seen `id`), then live ones until it ends."""
    await _owned_turn(db, turn_id, user)
    await db.close()
    return StreamingResponse(sse(turn_runner.tail(turn_id, after), turn_id=turn_id), media_type="text/event-stream", headers=SSE_HEADERS)


@router.get("/turns/{turn_id}/snapshot")
async def turn_snapshot(turn_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """Read the turn and its log in one statement. A client can resume strictly after lastSeq."""
    _, session = await _owned_turn(db, turn_id, user)
    rows = (await db.execute(
        select(AgentTurn.status, AgentTurn.session_id, AgentTurn.answer, AgentTurn.error_code,
               AgentSession.persona, AgentTurnEvent.seq, AgentTurnEvent.event, AgentTurnEvent.data)
        .select_from(AgentTurn)
        .join(AgentSession, AgentSession.id == AgentTurn.session_id)
        .outerjoin(AgentTurnEvent, AgentTurnEvent.turn_id == AgentTurn.id)
        .where(AgentTurn.id == turn_id, AgentSession.user_id == user.user_id)
        .order_by(AgentTurnEvent.seq)
    )).all()
    if not rows or not user.has(Persona(rows[0].persona).permission):
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Turn not found")
    first = rows[0]
    text = []
    events = []
    for row in rows:
        if row.event == "text_delta":
            text.append(row.data.get("delta", ""))
        elif row.event == "text_reset":
            text.clear()
        elif row.event in REPLAYED or row.event in {"tool_start", "tool_result", "done", "error", "compacted"}:
            events.append(_history_event(row.event, row.data))
    # The stream cursor belongs only to the log. Jobs run independently and
    # expose their current version without leaking their payload or credentials.
    jobs = []
    for action in await _refresh_actions(db, session, events):
        jobs.append({"kind": "action", "id": action.id, "status": action.status,
                     "version": action.version, "errorCode": action.error_code})
    drafts = {e["data"].get("draftId") for e in events if e["event"] in {"artifact", "draft_change", "permission"}}
    if drafts and session.course_id and session.persona == Persona.INSTRUCTOR.value:
        for draft in await db.scalars(select(LessonDraft).where(
            LessonDraft.id.in_(drafts), LessonDraft.course_id == session.course_id
        )):
            jobs.append({"kind": "lesson_draft", "id": draft.id, "status": draft.status,
                         "version": draft.version, "progress": progress(draft)})
    return {"turnId": turn_id, "sessionId": first.session_id, "status": first.status, "jobs": jobs,
            "answer": first.answer if first.answer is not None else "".join(text), "errorCode": first.error_code,
            "lastSeq": rows[-1].seq if rows[-1].seq is not None else -1, "events": events}


@router.get("/turns/{turn_id}")
async def turn_status(turn_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """Where a turn stands, and what it left, for a client that comes back after leaving it."""
    turn, session = await _owned_turn(db, turn_id, user)
    last_seq = await db.scalar(select(func.max(AgentTurnEvent.seq)).where(AgentTurnEvent.turn_id == turn.id))
    return {
        "id": turn.id,
        "sessionId": session.id,
        "sessionTitle": session.title,
        "status": turn.status,
        "errorCode": turn.error_code,
        "capabilityId": turn.capability_id,
        "lastSeq": last_seq,
        "result": await _turn_result(db, turn) if turn.status != "RUNNING" else None,
    }


@router.post("/turns/{turn_id}/cancel", status_code=202)
async def cancel_turn(turn_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """Stop a running turn; leaving the page no longer does."""
    turn, _ = await _owned_turn(db, turn_id, user)
    if turn.status == "RUNNING" and not turn_runner.cancel(turn.id):
        running = await ChatService._lock_running(db, turn.id)
        if running:
            await turn_runner.end(db, running, "INTERRUPTED", "The assistant stopped before it finished", False)
            await db.commit()
    return Response(status_code=202)


@router.get("/capabilities")
async def capabilities(
    placement: Placement = Query(default=Placement.HOME),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """What the panel can offer on this page, for its empty state and suggestion chips."""
    persona = resolve_persona(user, placement)
    governance = GovernanceService(db)
    items = registry.available(persona, placement.value, user.permissions, await governance.disabled_ids())
    return {
        "persona": persona.value,
        "policyAccepted": await governance.policy_accepted(user.user_id),
        "capabilities": [{"id": c.id, "title": c.title, "description": c.description, "writes": c.writes} for c in items],
    }


@router.get("/usage")
async def usage(
    placement: Placement = Query(default=Placement.HOME),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """AI credits used and left in the current period, from the one pool every placement spends."""
    resolve_persona(user, placement)  # still refuses a placement this account may not open
    return await CreditService(db).remaining(user.user_id)


def _for_panel(query, user: RequestUser, placement: Placement, scope_id: str | None):
    """Narrows the list to the conversations one panel can continue."""
    persona = resolve_persona(user, placement)
    query = query.where(AgentSession.persona == persona.value)
    # a learner has three panels: the lesson tutor, the lab tutor and the drawer on every other page
    if persona is Persona.LEARNER:
        own = (Placement.LESSON_PLAYER, Placement.LAB_PLAYER)
        query = query.where(AgentSession.placement == placement.value if placement in own
                            else AgentSession.placement.not_in([p.value for p in own]))
    if placement in OBJECT_FIELDS or persona is not Persona.LEARNER:
        query = query.where(AgentSession.placement == placement.value)
    return query.where(AgentSession.scope_id == scope_id)


async def _still_readable(user: RequestUser, rows) -> list:
    """The conversations whose course the user can still reach; one check per course and panel."""
    visible, checked = [], {}
    for row in rows:
        key = (row.persona, row.course_id, row.placement)
        if key not in checked:
            checked[key] = await _can_read(user, row)
        if checked[key]:
            visible.append(row)
    return visible


async def _can_read(user: RequestUser, row) -> bool:
    try:
        await require_access(chat_service.client, user, row)
    except ProblemDetailException as exc:
        if exc.status not in (403, 404):
            raise
        return False
    return True


@router.get("/sessions")
async def list_sessions(
    limit: int = Query(default=20, ge=1, le=50),
    placement: Placement | None = None,
    scope_id: str | None = Query(default=None, alias="scopeId", max_length=64),
    course_id: str | None = Query(default=None, alias="courseId", max_length=64),
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    """The user's conversations; given the panel's placement, only those that panel can continue."""
    _any_persona(user)
    query = select(AgentSession).where(AgentSession.user_id == user.user_id)
    if placement is not None:
        query = _for_panel(query, user, placement, scope_id)
    if course_id:
        query = query.where(AgentSession.course_id == course_id)
    rows = (await db.scalars(query.order_by(AgentSession.updated_at.desc(), AgentSession.id.desc()).limit(limit))).all()
    return {"items": [_session_view(row) for row in await _still_readable(user, rows)]}


@router.get("/sessions/{session_id}")
async def session_detail(session_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """One conversation's header: its summary and how full the model's context was after the latest turn."""
    session = await _owned(db, session_id, user)
    return await _session_detail(db, session)


@router.post("/sessions/{session_id}/compact")
async def compact_session(session_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """Fold the earlier turns into the session's summary now, before the window fills; charged like a turn."""
    session = await _owned(db, session_id, user)
    try:
        result = await chat_service.compact_session(db, session, user)
    except ModelAPIError as exc:
        raise ProblemDetailException(503, "LLM_UNAVAILABLE", "The AI model is unavailable", retryable=True) from exc
    except UnexpectedModelBehavior as exc:
        raise ProblemDetailException(502, "AGENT_EXECUTION_FAILED", "The summary could not be written", retryable=True) from exc
    if result is None:
        raise ProblemDetailException(409, "NOTHING_TO_COMPACT", "The conversation is still short enough to keep whole")
    return compaction_view(result)


@router.get("/sessions/{session_id}/messages")
async def session_messages(
    session_id: str,
    db: AsyncSession = Depends(get_db),
    user: RequestUser = Depends(current_user),
):
    session = await _owned(db, session_id, user)
    turns = (
        await db.scalars(select(AgentTurn).where(AgentTurn.session_id == session.id).order_by(AgentTurn.created_at))
    ).all()
    replay = REPLAYED | {"tool_start", "tool_result", "error"}
    # Failed and cancelled turns have a durable event log but no completed answer.
    failed = {turn.id: [] for turn in turns if turn.status == "FAILED"}
    if failed:
        rows = await db.execute(select(AgentTurnEvent.turn_id, AgentTurnEvent.event, AgentTurnEvent.data)
                                .where(AgentTurnEvent.turn_id.in_(failed), AgentTurnEvent.event.in_(replay))
                                .order_by(AgentTurnEvent.turn_id, AgentTurnEvent.seq))
        for turn_id, name, data in rows:
            failed[turn_id].append(_history_event(name, data))
    result = {
        "session": await _session_detail(db, session),
        "turns": [
            {
                "id": turn.id,
                "message": turn.user_message,
                "retryOfTurnId": turn.retry_of_turn_id,
                "answer": turn.answer,
                "status": turn.status,
                "capabilityId": turn.capability_id,
                "errorCode": turn.error_code,
                "attachments": (turn.context or {}).get("attachments", []),
                "events": failed.get(turn.id) or [_history_event(event["event"], event["data"])
                                                 for event in turn.events or [] if event.get("event") in replay],
                "context": _context(turn),
                "createdAt": turn.created_at.isoformat(),
            }
            for turn in turns
        ],
    }
    await _refresh_actions(db, session, (event for turn in result["turns"] for event in turn["events"]))
    return result


@router.delete("/sessions/{session_id}", status_code=204)
async def delete_session(session_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    session = await _owned(db, session_id, user)
    await db.refresh(session, with_for_update=True)
    await chat_service.ensure_idle(db, session.id)
    # Preserve the audit trail for unsettled turns.
    if await db.scalar(select(AgentTurn.id).where(
        AgentTurn.session_id == session.id, AgentTurn.reservation_id.in_(
            select(CreditReservation.id).where(CreditReservation.status == "REVIEW"))
    ).limit(1)):
        raise ProblemDetailException(409, "BILLING_REVIEW", "A turn still requires billing reconciliation")
    # Drafts and proposals outlive the chat row and need its id to be reopened.
    active_action = await db.scalar(select(PendingAction.id).where(
        PendingAction.session_id == session.id,
        PendingAction.status.in_(("PENDING", "APPROVED", "EXECUTING")),
    ).limit(1))
    if active_action:
        raise ProblemDetailException(409, "SESSION_HAS_ACTIONS", "Resolve pending actions before deleting the session")
    await db.execute(delete(AgentTurn).where(AgentTurn.session_id == session.id))
    await db.delete(session)
    await db.commit()
    return Response(status_code=204)


@router.get("/turns/{turn_id}/materials")
async def turn_materials(turn_id: str, db: AsyncSession = Depends(get_db), user: RequestUser = Depends(current_user)):
    """The excerpts of the instructor's files a turn read, fetched only when the list of sources is opened."""
    turn, _ = await _owned_turn(db, turn_id, user)
    return {"passages": material_passages(turn.model_messages)}


def _material_hits(messages: list | None):
    """The passages every materials_search of the turn returned."""
    for message in messages or []:
        for part in message.get("parts", []):
            content = part.get("content")
            if part.get("part_kind") == "tool-return" and part.get("tool_name") == "materials_search" and isinstance(content, dict):
                yield from content.get("results") or []


def material_passages(messages: list | None) -> list[dict]:
    """Numbered like the material_sources event, as the model got them, so a later edit of the file changes nothing."""
    passages = {}
    for hit in _material_hits(messages):
        if hit.get("segment") is None:
            continue
        prefix, sep, rest = hit["excerpt"].partition("] ")
        opened = sep and prefix.startswith("[") and len(prefix) <= 24
        passages[(hit["materialId"], hit["segment"])] = {"id": hit["materialId"], "segment": hit["segment"] + 1,
                                                         "text": rest if opened else hit["excerpt"]}
    return list(passages.values())


async def _owned_turn(db: AsyncSession, turn_id: str, user: RequestUser) -> tuple[AgentTurn, AgentSession]:
    _any_persona(user)
    turn = await db.get(AgentTurn, turn_id)
    session = await db.get(AgentSession, turn.session_id) if turn else None
    if turn is None:
        raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Turn not found")
    await require_access(chat_service.client, user, session)
    return turn, session


async def _turn_result(db: AsyncSession, turn: AgentTurn) -> dict:
    """A path draft the turn built (its title, size and whether every phase is filled, for the toast), else an answer.

    Read from the turn's log: a turn that failed after building (a deadline in its last answer) stored no events.
    """
    logged = (await db.scalars(
        select(AgentTurnEvent.data).where(AgentTurnEvent.turn_id == turn.id, AgentTurnEvent.event == "changed")
        .order_by(AgentTurnEvent.seq)
    )).all()
    changes = [change for data in logged for change in (data or {}).get("changes", [])] or [
        change for event in turn.events or [] if event.get("event") == "changed"
        for change in (event.get("data") or {}).get("changes", [])]
    drafts = [change["id"] for change in changes if change.get("entity") == "path_draft"]
    action = await db.get(PendingAction, drafts[-1]) if drafts else None
    if action is None:
        return {"kind": "answer"}
    items = (action.payload or {}).get("items") or []
    phases = list(dict.fromkeys(item.get("phase") for item in items if item.get("phase")))
    return {"kind": "path_draft", "actionId": action.id, "title": (action.payload or {}).get("title"),
            "phases": len(phases), "lessons": len(items), "complete": bool(items) and not (action.payload or {}).get("outline")}


async def _owned(db: AsyncSession, session_id: str, user: RequestUser) -> AgentSession:
    _any_persona(user)
    session = await db.get(AgentSession, session_id)
    await require_access(chat_service.client, user, session)
    return session


def _session_view(session: AgentSession) -> dict:
    return {
        "id": session.id,
        "persona": session.persona,
        "placement": session.placement,
        "title": session.title,
        "courseId": session.course_id, "scopeId": session.scope_id,
        "updatedAt": session.updated_at.isoformat(),
    }


def _context(turn: AgentTurn) -> dict | None:
    return {"tokens": turn.context_tokens, "limit": turn.context_limit, **settings.context_thresholds()} if turn.context_tokens is not None else None


async def _session_detail(db: AsyncSession, session: AgentSession) -> dict:
    last = (await db.scalars(
        select(AgentTurn)
        .where(AgentTurn.session_id == session.id, AgentTurn.status == "COMPLETED",
               AgentTurn.created_at > session.context_reset_at if session.context_reset_at else True)
        .order_by(AgentTurn.created_at.desc())
        .limit(1)
    )).one_or_none()
    context = _context(last) if last else None
    return {
        **_session_view(session),
        **settings.context_thresholds(),
        "summary": session.summary,
        "compactedMessages": session.compacted_messages or 0,
        "summaryTurnId": session.summary_turn_id,
        "contextTokens": context["tokens"] if context else None,
        "contextLimit": context["limit"] if context else None,
    }
