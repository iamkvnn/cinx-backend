"""One chat turn: checks that must fail as HTTP errors first, then the streamed agent run."""

import asyncio
import functools
import json
import logging
import time
import uuid
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass, replace
from datetime import datetime, timezone
from typing import Any, Literal

import anyio
from pydantic import BaseModel, Field
from pydantic_ai import ModelMessagesTypeAdapter, RunUsage, UsageLimitExceeded
from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.actions.entities import PendingAction
from app.actions.service import ActionService, payload_hash
from app.agent import language, modes
from app.agent.deps import AgentDeps, ContextRef, PageContext
from app.agent.grounded import stream_lanes
from app.agent.modes import TutorMode
from app.agent.persona import Placement, resolve_persona
from app.agent.registry import Capability, CapabilityRegistry, Persona, registry
from app.agent.runtime import TurnResult, turn_deadline
from app.billing.credits import CreditService, credits_for
from app.knowledge.embedder import Embedder
from app.knowledge.service import KnowledgeService
from app.lesson_drafts.service import AgentDraftAccess
from app.core.config import settings
from app.core.metrics import TOKENS, TURN_SECONDS, TURNS, TUTOR_MODE_TURNS
from app.core.problem import ProblemDetailException, problem_detail_body
from app.governance.service import GovernanceService
from app.llm.budget import BudgetModel
from app.llm.context_window import ContextWindows, context_windows
from app.llm.gateway import ModelTier, model_for
from app.memory.actions import MEMORY_SAVE
from app.models.errors import KEY_INVALID, key_failure, provider_said
from app.models.service import AUTO, OWN_KEY, Choice, ModelCatalog, Resolved
from app.memory.service import MemoryService
from app.memory.entities import MemoryConsent
from app.security.auth import RequestUser
from app.sessions.access import OBJECT_FIELDS, require_access, scope_id
from app.sessions.compaction import Compaction, Compactor, turns_after_summary
from app.sessions.entities import AdminToolAudit, AgentSession, AgentTurn, AgentTurnEvent, SessionSource
from app.knowledge.entities import KnowledgeChunk, KnowledgeDocument
from app.tools.http import ServiceClient, service_client


CHAT_INSTANCE = "/api/v1/assistant/chat"
logger = logging.getLogger(__name__)


class CardAnswer(BaseModel):
    questionId: str = Field(min_length=1, max_length=24)
    option: int = Field(ge=0, le=5)


class ChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=8000)
    placement: Placement = Placement.HOME
    sessionId: str | None = Field(default=None, max_length=36)
    clientRequestId: str | None = Field(default=None, min_length=1, max_length=120)
    retryOfTurnId: str | None = Field(default=None, min_length=1, max_length=36)
    context: PageContext = Field(default_factory=PageContext)
    # Scope stays bound even when the user removes the page chip from the prompt.
    scopeCourseId: str | None = Field(default=None, max_length=64)
    scopeObjectId: str | None = Field(default=None, max_length=64)
    # a tutor mode pins the lesson tutor and its rules; only the lesson player sends one
    mode: TutorMode | None = None
    # what the user attached with "@"; with the page that makes at most three, so a small model reads them all
    attachments: list[ContextRef] = Field(default_factory=list, max_length=2)
    # the card this message answers, so the answer is bound to it and not guessed from the text: a question's option,
    # or an outline the instructor approves
    answer: CardAnswer | None = None
    approve: str | None = Field(default=None, max_length=24)
    # the model to run this conversation on from now: auto, platform:<entry> or own:<entry>; omitted keeps the current one
    model: str | None = Field(default=None, max_length=60)
    # how much the model reasons for this message, on a model that reasons; omitted runs it at its own level
    effort: Literal["low", "medium", "high"] | None = None



def _in_turn(lock: asyncio.Lock, call):
    """Tools of one model step run at the same time but share the turn's database session: one uses it at a time."""
    @functools.wraps(call)
    async def run(*args, **kwargs):
        async with lock:
            return await call(*args, **kwargs)
    return run


class _DraftsInTurn:
    """The lesson drafts of a turn, behind the same lock."""

    def __init__(self, drafts: AgentDraftAccess, lock: asyncio.Lock):
        self._drafts, self._lock = drafts, lock

    def __getattr__(self, name: str):
        return _in_turn(self._lock, getattr(self._drafts, name))


@dataclass
class PreparedTurn:
    turn_id: str
    session_id: str
    persona: Persona
    request: ChatRequest
    available: dict[str, Capability]
    preselected: Capability | None
    replay: list[dict[str, Any]] | None = None
    reservation_id: str | None = None
    mode_step: int = 0
    # the model this turn runs on and who pays; None on a replayed turn
    choice: Choice | None = None
    follow_existing: bool = False
    stage_terminal: Callable[[AsyncSession, dict[str, Any]], None] | None = None
    meter: tuple[Resolved, RunUsage] | None = None


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


async def _still_current(db: AsyncSession, hits: list, ids: set, source: str, namespace: str | None) -> bool:
    """Whether every hit still matches its document. Writers lock the documents before invalidating sessions, and a
    replacement reuses the document id with new chunks, even for unversioned files."""
    live = dict((await db.execute(select(KnowledgeDocument.id, KnowledgeDocument.version).where(
        KnowledgeDocument.id.in_(ids), KnowledgeDocument.source_type == source,
        KnowledgeDocument.namespace == namespace
    ).order_by(KnowledgeDocument.id).with_for_update(read=True))).all())
    chunks = set((await db.execute(select(KnowledgeChunk.id, KnowledgeChunk.document_id, KnowledgeChunk.content).where(
        KnowledgeChunk.id.in_([h.chunk_id for h in hits]), KnowledgeChunk.source_type == source
    ))).tuples().all())
    return not any(h.document_id not in live or (h.revision is not None and live[h.document_id] != h.revision)
                   or (h.chunk_id, h.document_id, h.content) not in chunks for h in hits)


def _same_place(session: AgentSession, request: ChatRequest, persona: Persona, course: str | None) -> None:
    """Refuses to continue a conversation from another screen or another resource."""
    scoped = {*OBJECT_FIELDS, Placement.INSTRUCTOR_COURSE, Placement.LESSON_PLAYER,
              Placement.ADMIN_OPERATIONS, Placement.ADMIN_MODERATION}
    if ((request.placement in scoped or Placement(session.placement) in scoped)
            and session.placement != request.placement.value):
        raise ProblemDetailException(409, "CONFLICT", "The conversation belongs to another screen")
    in_course = persona is Persona.INSTRUCTOR or request.placement in (Placement.LESSON_PLAYER, Placement.LAB_PLAYER)
    if session.scope_id != scope_id(request) or (course and session.course_id != course and in_course):
        raise ProblemDetailException(409, "CONFLICT", "The conversation belongs to another resource")


class ChatService:
    def __init__(
        self,
        session_factory: async_sessionmaker[AsyncSession],
        capabilities: CapabilityRegistry = registry,
        client: ServiceClient = service_client,
        model_resolver=model_for,
        credit_service: Callable[[AsyncSession], CreditService] = CreditService,
        embedder: Embedder | None = None,
        windows: ContextWindows = context_windows,
        compactor: Compactor | None = None,
        catalog: Callable[[AsyncSession], ModelCatalog] = ModelCatalog,
    ):
        self.catalog = catalog
        self._compacting: set[str] = set()
        self.embedder = embedder
        self.windows = windows
        self.compactor = compactor or Compactor(model_resolver, credit_service, windows)
        self.session_factory = session_factory
        self.capabilities = capabilities
        self.client = client
        self.model_resolver = model_resolver
        self.credit_service = credit_service

    async def prepare(self, db: AsyncSession, user: RequestUser, request: ChatRequest, idempotency_key: str) -> PreparedTurn:
        if any(ref.kind == "lab_excerpt" for ref in request.attachments) and request.placement is not Placement.LAB_PLAYER:
            raise ProblemDetailException(400, "VALIDATION_FAILED", "Only the lab tutor accepts lab excerpts")
        if request.mode and request.placement is not Placement.LESSON_PLAYER:
            raise ProblemDetailException(400, "MODE_NOT_ALLOWED", "A tutor mode is only for the lesson player")
        persona = resolve_persona(user, request.placement)
        governance = GovernanceService(db, self.capabilities)
        if not await governance.policy_accepted(user.user_id):
            raise ProblemDetailException(403, "AI_POLICY_NOT_ACCEPTED", "Accept the AI assistant policy first")
        available = {
            capability.id: capability
            for capability in self.capabilities.available(
                persona, request.placement.value, user.permissions, await governance.disabled_ids()
            )
        }
        if not available:
            raise ProblemDetailException(403, "CAPABILITY_DISABLED", "The assistant has nothing it can do on this page")
        if request.mode and modes.TUTOR_CAPABILITY not in available:
            raise ProblemDetailException(403, "CAPABILITY_DISABLED", "The lesson tutor is turned off")

        if request.retryOfTurnId and not (request.clientRequestId and request.sessionId):
            raise ProblemDetailException(400, "VALIDATION_FAILED", "Retry needs a session and a new clientRequestId")
        if request.clientRequestId is not None and request.clientRequestId != idempotency_key:
            raise ProblemDetailException(400, "VALIDATION_FAILED", "clientRequestId must match Idempotency-Key")

        async def replay_request() -> PreparedTurn | None:
            if not request.clientRequestId:
                return None
            prior = await db.scalar(select(AgentTurn).where(
                AgentTurn.request_owner_id == user.user_id,
                AgentTurn.client_request_id == request.clientRequestId,
            ))
            if prior is None:
                return None
            await require_access(self.client, user, await db.get(AgentSession, prior.session_id))
            if prior.request_fingerprint != payload_hash(request.model_dump(mode="json")):
                raise ProblemDetailException(409, "IDEMPOTENCY_KEY_REUSED", "Request payload changed")
            if prior.capability_id and prior.capability_id not in available:
                raise ProblemDetailException(403, "CAPABILITY_DISABLED", "The original capability is unavailable")
            return PreparedTurn(prior.id, prior.session_id, persona, request, available, None, follow_existing=True)

        replay = await replay_request()
        if replay:
            return replay
        session = await self._session(db, user, persona, request)
        existing = (
            await db.scalars(
                select(AgentTurn).where(AgentTurn.session_id == session.id, AgentTurn.idempotency_key == idempotency_key)
            )
        ).one_or_none()
        mode = request.mode.value if request.mode else None
        if existing and (existing.client_request_id or request.clientRequestId):
            # Another sender may have committed while we were waiting for the session lock.
            replay = await replay_request()
            if replay:
                return replay
            raise ProblemDetailException(409, "IDEMPOTENCY_KEY_REUSED", "This key belongs to another request")
        if existing and existing.status == "COMPLETED":
            if existing.user_message != request.message or existing.mode != mode:
                raise ProblemDetailException(409, "IDEMPOTENCY_KEY_REUSED", "This key was used for another message")
            return PreparedTurn(existing.id, session.id, persona, request, available, None, replay=existing.events or [])
        if existing and existing.status == "RUNNING":
            raise ProblemDetailException(409, "SESSION_BUSY", "This message is still being answered", retryable=True)
        await self.ensure_idle(db, session.id)

        if request.retryOfTurnId:
            original = await db.get(AgentTurn, request.retryOfTurnId)
            if (original is None or original.session_id != session.id or original.request_owner_id != user.user_id
                    or original.status != "FAILED" or request.approve or request.answer
                    or not await _retry_allowed(db, original, persona, original.error_code)):
                raise ProblemDetailException(409, "RETRY_NOT_ALLOWED", "This turn cannot be retried automatically")
            # Keep the original inputs, including the initial create-session marker.
            payload = request.model_dump(mode="json")
            payload.update(clientRequestId=original.client_request_id, retryOfTurnId=original.retry_of_turn_id)
            if all(payload_hash({**payload, "sessionId": sid}) != original.request_fingerprint
                   for sid in (None, session.id)):
                raise ProblemDetailException(409, "RETRY_NOT_ALLOWED", "A changed prompt must start a new turn")

        choice = await self._choice(db, user, session, request)
        turn = existing or AgentTurn(id=str(uuid.uuid4()), session_id=session.id, idempotency_key=idempotency_key)
        turn.status = "RUNNING"
        turn.user_message = request.message
        turn.mode = mode
        turn.context = request.context.model_dump(exclude_none=True)
        if request.attachments:
            turn.context["attachments"] = [ref.model_dump() for ref in request.attachments]
        turn.error_code = None
        turn.credits_charged = 0
        turn.created_at = utcnow()
        turn.finished_at = None
        if request.clientRequestId:
            turn.request_owner_id = user.user_id
            turn.client_request_id = request.clientRequestId
            turn.request_fingerprint = payload_hash(request.model_dump(mode="json"))
            turn.retry_of_turn_id = request.retryOfTurnId
        db.add(turn)
        try:
            # Claim the request before reserving credits. A losing session insert rolls back too.
            await db.flush()
        except IntegrityError as exc:
            await db.rollback()
            replay = await replay_request()
            if replay:
                return replay
            if request.retryOfTurnId and await db.scalar(
                select(AgentTurn.id).where(AgentTurn.retry_of_turn_id == request.retryOfTurnId)
            ):
                raise ProblemDetailException(409, "RETRY_ALREADY_STARTED", "A retry already exists") from exc
            raise
        turn.reservation_id = None if persona is Persona.ADMIN or choice.billing == OWN_KEY else str(uuid.uuid4())
        if turn.reservation_id:
            await self.credit_service(db).reserve(
                user.user_id, turn.reservation_id, settings.AGENT_TURN_CREDIT_CAP, commit=False
            )
        await db.commit()
        if request.mode:
            preselected = available[modes.TUTOR_CAPABILITY]
            step = modes.step_of(await self._recent_modes(db, session.id, turn.id))
        else:
            preselected, step = available.get(session.last_capability_id or ""), 0
        return PreparedTurn(turn.id, session.id, persona, request, available, preselected,
                            reservation_id=turn.reservation_id, mode_step=step, choice=choice)

    async def stream(self, user: RequestUser, prepared: PreparedTurn) -> AsyncIterator[dict[str, Any]]:
        if prepared.replay is not None:
            for event in prepared.replay:
                yield event
            return
        async with self.session_factory() as db:
            yield _event("session", {"sessionId": prepared.session_id, "turnId": prepared.turn_id,
                                     "persona": prepared.persona.value,
                                     **({"model": prepared.choice.view()} if prepared.choice else {})})
            ref = prepared.choice.ref if prepared.choice else AUTO
            deps = self._deps(db, user, prepared)
            deps.attachments = list(prepared.request.attachments)
            answered = await self._answered_cards(db, prepared)
            active_session = await db.get(AgentSession, prepared.session_id)
            reset_at = active_session.context_reset_at
            deps.summary = active_session.summary
            deps.session_actions = await self._session_actions(db, prepared.session_id)
            if prepared.persona is Persona.LEARNER and await MemoryService(db).consented(user.user_id):
                deps.memory_enabled = True
                deps.memories = [f"{m.kind}: {m.text}" for m in await MemoryService(db).for_prompt(user.user_id)]
                await db.commit()
            if prepared.preselected and not prepared.request.mode:
                deps.previous_capability_id = prepared.preselected.id
            elif prepared.preselected:
                deps.selected = prepared.preselected
                # a mode the learner picked pins the tutor: the model may not switch capability
                deps.preloaded = prepared.request.mode is not None
            tier = prepared.preselected.model_tier if prepared.preselected else ModelTier.DEFAULT
            catalog = self.catalog(db)
            try:
                resolved = await catalog.resolve(user.user_id, ref, tier, self.model_resolver, prepared.request.effort)
                if prepared.choice and prepared.choice.billing == OWN_KEY and not resolved.own_key:
                    # A concurrent deletion happened after the session event and the credit decision.
                    # Never run a paid call on an unreserved own-key turn.
                    raise ProblemDetailException(409, "CONTEXT_CHANGED", "Model selection changed. Please retry.", retryable=True)
            except ProblemDetailException as exc:
                yield await self._fail(db, prepared, exc.code, exc.detail, exc.retryable, resets_at=exc.resets_at)
                return
            window = resolved.context_window or await self.windows.limit(resolved.name or settings.LLM_DEFAULT_MODEL)
            compacted = await self._auto_compact(db, user, prepared.session_id, ref, window)
            if compacted:
                deps.summary = compacted.summary
                yield _compacted_event(compacted)

            async def check_context():
                async with self.session_factory() as check_db:
                    current = await check_db.get(AgentSession, prepared.session_id)
                    if not current or current.context_reset_at != reset_at:
                        raise ProblemDetailException(409, "CONTEXT_CHANGED", "Context changed. Please ask again.")

            model = BudgetModel(resolved.model, window, check_context)
            usage = RunUsage()
            prepared.meter = (resolved, usage)
            recorded: list[dict[str, Any]] = [_compacted_event(compacted)] if compacted else []
            for event in answered:
                recorded.append(event)
                yield event
            # call id -> (tool, input), so the admin audit row of a result carries what was asked
            tool_inputs: dict[str, tuple[str, dict]] = {}
            outcome = "failed"
            started = time.monotonic()
            try:
                with anyio.fail_after(turn_deadline(prepared.available.values())):
                    async for item in stream_lanes(_for_model(prepared.request), deps,
                                                   await self._history(db, prepared.session_id), model, usage,
                                                   resolved.settings):
                        if isinstance(item, TurnResult):
                            if item.new_messages and getattr(item.new_messages[-1], "finish_reason", None) == "length":
                                # out of output tokens: a cut answer must not pass for a whole one
                                item = replace(item, answer=f"{item.answer}\n\n{language.CUT_SHORT.text(deps.reply_language)}")
                            # Serialize finalization with memory or source invalidation.
                            await db.refresh(active_session, with_for_update=True)
                            if active_session.context_reset_at != reset_at:
                                raise ProblemDetailException(409, "CONTEXT_CHANGED", "Context changed. Please ask again.")
                            turn = await self._lock_running(db, prepared.turn_id)
                            if turn is None:
                                return
                            charged = await self._charge(db, prepared)
                            model_name = resolved.name
                            context = None
                            if item.context_tokens is not None:
                                context = {"tokens": item.context_tokens, "limit": window, **settings.context_thresholds()}
                            done = _event("done", {"answer": item.answer, "capabilityId": item.capability_id,
                                                   "credits": charged, "billing": resolved.choice.billing,
                                                   **({"context": context} if context else {})})
                            recorded.append(done)
                            await self._complete(db, prepared, turn, item, recorded, charged, model_name, context)
                            outcome = "completed"
                            yield done
                        else:
                            if prepared.persona is Persona.ADMIN:
                                async with deps.db_lock:
                                    await self._audit_admin_tool(db, user, deps, item, tool_inputs)
                            # Progress consumers need the tool identity, never its arguments.
                            if item["event"] == "tool_start":
                                item = {**item, "data": {**item["data"], "input": {}}}
                            if item["event"] != "text_delta":
                                recorded.append(item)
                            yield item
            except ProblemDetailException as exc:
                yield await self._fail(db, prepared, exc.code, exc.detail, exc.retryable, resets_at=exc.resets_at)
            except TimeoutError:
                yield await self._fail(db, prepared, "AGENT_EXECUTION_FAILED", "The assistant took too long", True)
            except UsageLimitExceeded:
                yield await self._fail(db, prepared, "AGENT_EXECUTION_FAILED", "The task needed too many steps", False)
            except ModelAPIError as exc:
                logger.warning("Model API failed in turn %s: %s", prepared.turn_id, provider_said(exc))
                refusal = key_failure(exc) if resolved.own_key else None
                if refusal is None:
                    yield await self._fail(db, prepared, "LLM_UNAVAILABLE", "The AI model is unavailable", True)
                else:
                    # the user's key or account, not the platform: say which, and never retry on the platform's model
                    failed = await self._fail(db, prepared, refusal[0], refusal[1], False)
                    if refusal[0] == KEY_INVALID:
                        await catalog.refused(resolved.key_id)
                    yield failed
            except UnexpectedModelBehavior as exc:
                # Retries used up (rejected output, invalid tool calls): the model, not the server, failed.
                logger.warning("Model gave up in turn %s: %s", prepared.turn_id, provider_said(exc))
                yield await self._fail(db, prepared, "AGENT_EXECUTION_FAILED", "The assistant could not finish this task", True)
            except Exception:
                logger.exception("Agent turn %s failed", prepared.turn_id)
                yield await self._fail(db, prepared, "INTERNAL_ERROR", "An unexpected error occurred", False)
            finally:
                # Normal failures settle together with their terminal event. Cancellation
                # is finalized by TurnRunner after this generator releases its transaction.
                capability = deps.selected.id if deps.selected else "none"
                TURNS.labels(prepared.persona.value, capability, outcome).inc()
                TURN_SECONDS.labels(prepared.persona.value).observe(time.monotonic() - started)
                if prepared.request.mode:
                    TUTOR_MODE_TURNS.labels(prepared.request.mode.value, outcome).inc()

    def _proposers(self, db: AsyncSession, user: RequestUser, prepared: PreparedTurn, holder: dict):
        """The two tools that put something on an approval card."""
        def card(action, note: str) -> dict[str, Any]:
            return {"status": "PENDING_APPROVAL", "note": note,
                    "pendingAction": {"id": action.id, "type": action.type, "version": action.version,
                                      "preview": action.preview, "expiresAt": action.expires_at.isoformat()}}

        async def propose(type_id: str, payload: dict[str, Any]) -> dict[str, Any]:
            capability = holder["deps"].selected
            if capability is None:
                raise ValueError("No capability selected")
            action = await ActionService(db).propose(
                type_id=type_id, payload=payload, actor=user, persona=prepared.persona.value,
                capability_id=capability.id, allowed_types=capability.action_types, session_id=prepared.session_id,
            )
            return card(action, "Nothing is saved yet. Tell the user it is waiting for their approval in the panel.")

        async def propose_memory(kind: str, text: str) -> dict[str, Any]:
            if not await db.get(MemoryConsent, user.user_id, populate_existing=True, with_for_update=True):
                return {"error": "Memory consent has been withdrawn."}
            action = await ActionService(db).propose(
                type_id=MEMORY_SAVE, payload={"kind": kind, "text": text}, actor=user, persona=prepared.persona.value,
                capability_id="learner.memory", allowed_types=frozenset({MEMORY_SAVE}), session_id=prepared.session_id,
            )
            return card(action, "Nothing is remembered yet. The learner approves or dismisses it in the panel.")

        return propose, propose_memory

    def _drafts(self, db: AsyncSession, user: RequestUser, prepared: PreparedTurn):
        """The tools that read and change the draft waiting in this conversation."""
        async def find_draft(types: frozenset[str], pending: bool = True) -> dict[str, Any] | None:
            query = select(PendingAction).where(
                PendingAction.session_id == prepared.session_id, PendingAction.actor_user_id == user.user_id,
                PendingAction.type.in_(types))
            if pending:
                query = query.where(PendingAction.status == "PENDING")
            action = (await db.scalars(query.order_by(PendingAction.created_at.desc()).limit(1))).one_or_none()
            return _draft_view(action) if action else None

        async def revise_draft(action_id: str, payload: dict[str, Any]) -> dict[str, Any]:
            return _draft_view(await ActionService(db).update_draft(action_id, user, payload))

        return find_draft, revise_draft

    def _search(self, db: AsyncSession, prepared: PreparedTurn):
        """Knowledge search that records which documents the conversation read."""
        async def search(query, source, top_k, namespace=None, whole_under=0):
            service = KnowledgeService(db, self.embedder)
            for _ in range(2):
                hits = await service.search(query, source, top_k, namespace, whole_under)
                if not hits:
                    return []
                ids = {h.document_id for h in hits}
                if not await _still_current(db, hits, ids, source, namespace):
                    await db.commit()
                    continue
                seen = set((await db.scalars(select(SessionSource.document_id).where(
                    SessionSource.session_id == prepared.session_id, SessionSource.document_id.in_(ids)
                ))).all())
                db.add_all(SessionSource(session_id=prepared.session_id, document_id=key) for key in ids - seen)
                await db.commit()
                return hits
            return []

        return search

    def _deps(self, db: AsyncSession, user: RequestUser, prepared: PreparedTurn) -> AgentDeps:
        holder: dict[str, AgentDeps] = {}
        lock = asyncio.Lock()
        propose, propose_memory = self._proposers(db, user, prepared, holder)
        find_draft, revise_draft = self._drafts(db, user, prepared)
        deps = AgentDeps(
            user=user, persona=prepared.persona, placement=prepared.request.placement,
            context=prepared.request.context, session_id=prepared.session_id, available=prepared.available,
            client=self.client,
            db_lock=lock,
            propose=_in_turn(lock, propose),
            find_draft=_in_turn(lock, find_draft),
            revise_draft=_in_turn(lock, revise_draft),
            search_knowledge=_in_turn(lock, self._search(db, prepared)),
            propose_memory=_in_turn(lock, propose_memory),
            lesson_drafts=_DraftsInTurn(AgentDraftAccess(db, self.client, user, parent_id=prepared.reservation_id,
                                                         model_ref=prepared.choice.ref if prepared.choice else None), lock),
            shown_outline=_in_turn(lock, lambda outline_id: self._shown_outline(db, prepared, outline_id)),
            mode=prepared.request.mode,
            mode_step=prepared.mode_step,
        )
        holder["deps"] = deps
        return deps

    async def _continued(self, db: AsyncSession, user: RequestUser, persona: Persona, request: ChatRequest,
                         course: str | None) -> AgentSession:
        """The named conversation, when this screen may go on with it."""
        session = await db.get(AgentSession, request.sessionId, with_for_update=True)
        if session is None or session.user_id != user.user_id:
            raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Session not found")
        if session.persona != persona.value:
            raise ProblemDetailException(409, "CONFLICT", "This session belongs to another assistant persona")
        await require_access(self.client, user, session)
        # a path drafted beside a lesson or a lab opens in the path workspace, where the same talk goes on
        if (request.placement is Placement.LEARNING_PATH
                and Placement(session.placement) in (Placement.LESSON_PLAYER, Placement.LAB_PLAYER)):
            return session
        _same_place(session, request, persona, course)
        return session

    async def _session(self, db: AsyncSession, user: RequestUser, persona: Persona, request: ChatRequest) -> AgentSession:
        course = request.scopeCourseId or request.context.courseId
        if request.scopeCourseId and request.context.courseId and request.scopeCourseId != request.context.courseId:
            raise ProblemDetailException(409, "CONFLICT", "Page and course scope differ")
        if request.sessionId:
            return await self._continued(db, user, persona, request, course)
        session = AgentSession(
            id=str(uuid.uuid4()), user_id=user.user_id, persona=persona.value, placement=request.placement.value,
            title=request.message[:120], created_at=utcnow(), updated_at=utcnow(),
            scope_id=scope_id(request),
            course_id=course if persona is Persona.INSTRUCTOR or request.placement in (Placement.LESSON_PLAYER, Placement.LAB_PLAYER) else None,
        )
        await require_access(self.client, user, session)
        db.add(session)
        await db.flush()
        return session

    async def compact_session(self, db: AsyncSession, session: AgentSession, user: RequestUser):
        # reserve() commits before the model call. Keep the single-process guard
        # across that commit, without holding a database lock for the whole call.
        await db.refresh(session, with_for_update=True)
        session_id = session.id
        await self.ensure_idle(db, session_id)
        self._compacting.add(session_id)
        try:
            await db.commit()
            resolved = await self.catalog(db).resolve(
                user.user_id, session.model_ref, ModelTier.FAST, self.compactor.model_resolver
            )
            return await self.compactor.compact(db, session, user.user_id, resolved)
        finally:
            self._compacting.discard(session_id)

    async def ensure_idle(self, db: AsyncSession, session_id: str) -> None:
        if session_id in self._compacting:
            raise ProblemDetailException(409, "SESSION_BUSY", "Compaction in progress", retryable=True)
        # Only the runner can finalize a live turn. Startup recovery owns orphans.
        if await db.scalar(select(AgentTurn.id).where(
            AgentTurn.session_id == session_id, AgentTurn.status == "RUNNING"
        ).limit(1)):
            raise ProblemDetailException(409, "SESSION_BUSY", "The assistant is still answering", retryable=True)

    async def _audit_admin_tool(self, db: AsyncSession, user: RequestUser, deps: AgentDeps, item: dict[str, Any],
                                tool_inputs: dict[str, tuple[str, dict]]) -> None:
        """Every admin tool call leaves a row: who, which capability and tool, a hash of the input, and the outcome."""
        data = item.get("data") or {}
        if item.get("event") == "tool_start":
            tool_inputs[data.get("callId", "")] = (data.get("name", ""), data.get("input") or {})
            return
        if item.get("event") != "tool_result":
            return
        name, arguments = tool_inputs.pop(data.get("callId", ""), (data.get("name", ""), {}))
        db.add(AdminToolAudit(
            id=str(uuid.uuid4()), user_id=user.user_id, session_id=deps.session_id,
            capability_id=deps.selected.id if deps.selected else None, tool=name[:120],
            input_hash=payload_hash(arguments), outcome="ok" if data.get("ok") else "error", mfa=user.mfa,
            occurred_at=utcnow(),
        ))
        await db.commit()

    async def _session_actions(self, db: AsyncSession, session_id: str) -> list[dict[str, Any]]:
        rows = (
            await db.scalars(
                select(PendingAction)
                .where(PendingAction.session_id == session_id)
                .order_by(PendingAction.created_at.desc())
                .limit(10)
            )
        ).all()
        return [{"id": a.id, "type": a.type, "status": a.status, "errorCode": a.error_code,
                 # an approved ops query is read by the model on the next turn; the result was redacted when it ran
                 **({"result": json.dumps(a.result, ensure_ascii=False)[:4000]} if a.type == "ops.run_query" and a.result else {})}
                for a in reversed(rows)]

    async def _recent_modes(self, db: AsyncSession, session_id: str, turn_id: str) -> list[str | None]:
        """The modes of the session's latest completed turns before this one, newest first."""
        rows = await db.scalars(
            select(AgentTurn.mode)
            .where(AgentTurn.session_id == session_id, AgentTurn.status == "COMPLETED", AgentTurn.id != turn_id)
            .order_by(AgentTurn.created_at.desc())
            .limit(2 * (modes.CHECK_QUESTIONS + 1))
        )
        return list(rows.all())

    async def _cards(self, db: AsyncSession, prepared: PreparedTurn, name: str) -> dict[str, dict[str, Any]]:
        """The cards of one kind the recent earlier turns of this conversation showed, by id."""
        # events only, newest turns only: a card answered long ago is no longer asked about
        session = await db.get(AgentSession, prepared.session_id)
        recent = (await db.execute(select(AgentTurn.id, AgentTurn.status, AgentTurn.events)
                                   .where(AgentTurn.session_id == prepared.session_id, AgentTurn.id != prepared.turn_id,
                                          AgentTurn.created_at > session.context_reset_at if session.context_reset_at else True)
                                   .order_by(AgentTurn.created_at.desc())
                                   .limit(settings.AGENT_HISTORY_MESSAGES // 2))).all()
        failed = {row.id: [] for row in recent if row.status == "FAILED"}
        if failed:
            for key, data in await db.execute(select(AgentTurnEvent.turn_id, AgentTurnEvent.data).where(
                AgentTurnEvent.turn_id.in_(failed), AgentTurnEvent.event == name
            ).order_by(AgentTurnEvent.seq)):
                failed[key].append({"event": name, "data": data})
        return {event["data"]["id"]: event["data"] for row in reversed(recent)
                for event in failed.get(row.id) or row.events or []
                if event.get("event") == name and isinstance(event.get("data"), dict) and event["data"].get("id")}

    async def _shown_outline(self, db: AsyncSession, prepared: PreparedTurn, outline_id: str) -> dict[str, Any] | None:
        """An outline the instructor has seen and answered: it comes from an earlier turn, never from this one."""
        return (await self._cards(db, prepared, "outline")).get(outline_id)

    async def _answered_cards(self, db: AsyncSession, prepared: PreparedTurn) -> list[dict[str, Any]]:
        """`question_answered` / `outline_approved` for the card this message answers, when that card exists."""
        request, events = prepared.request, []
        if request.answer:
            question = (await self._cards(db, prepared, "question")).get(request.answer.questionId)
            if question and request.answer.option < len(question.get("options") or []):
                events.append(_event("question_answered", {"id": question["id"], "option": request.answer.option}))
        if request.approve and request.approve in await self._cards(db, prepared, "outline"):
            events.append(_event("outline_approved", {"id": request.approve}))
        return events

    async def _history(self, db: AsyncSession, session_id: str):
        """The turns after the summary, newest kept; what the summary folded is in the instructions instead."""
        session = await db.get(AgentSession, session_id)
        turns = []
        for turn in await turns_after_summary(db, session, limit=settings.AGENT_HISTORY_MESSAGES // 2):
            messages = ModelMessagesTypeAdapter.validate_python(turn.model_messages or [])
            # Instructions are rebuilt from current permissions, page and consent.
            for message in messages:
                if message.kind == "request":
                    message.instructions = None
            turns.append(messages)
        return [message for turn in turns for message in turn]

    async def _choice(self, db: AsyncSession, user: RequestUser, session: AgentSession, request: ChatRequest) -> Choice:
        """The model of this conversation: the one just picked, else the session's, else the user's last pick."""
        catalog = self.catalog(db)
        asked = request.model or session.model_ref or await catalog.preference(user.user_id)
        choice = await catalog.choose(user.user_id, asked)
        # A removed key or unavailable model falls back before reserving credits.
        session.model_ref = choice.ref
        if request.model:
            await catalog.remember(user.user_id, choice.ref)
        return choice

    async def _auto_compact(self, db: AsyncSession, user: RequestUser, session_id: str, ref: str = AUTO,
                            window: int | None = None) -> Compaction | None:
        """Compact before a turn once the last one filled AGENT_COMPACT_AT of the window; a failure only skips it."""
        last = (await db.scalars(
            select(AgentTurn)
            .where(AgentTurn.session_id == session_id, AgentTurn.status == "COMPLETED")
            .order_by(AgentTurn.created_at.desc())
            .limit(1)
        )).one_or_none()
        if last is None or not last.context_tokens or not (window or last.context_limit):
            return None
        if last.context_tokens < settings.AGENT_COMPACT_AT * (window or last.context_limit):
            return None
        try:
            resolved = await self.catalog(db).resolve(user.user_id, ref, ModelTier.FAST, self.compactor.model_resolver)
            return await self.compactor.compact(db, await db.get(AgentSession, session_id), user.user_id, resolved)
        except (ProblemDetailException, ModelAPIError, UnexpectedModelBehavior) as exc:
            # no credits or no model: the turn still runs, on the windowed history
            logger.warning("Compaction skipped for session %s: %s", session_id, exc)
            await db.rollback()
            return None

    @staticmethod
    async def _lock_running(db: AsyncSession, turn_id: str) -> AgentTurn | None:
        return await db.scalar(select(AgentTurn).where(
            AgentTurn.id == turn_id, AgentTurn.status == "RUNNING"
        ).with_for_update().execution_options(populate_existing=True))

    async def _charge(self, db: AsyncSession, prepared: PreparedTurn) -> int:
        if not prepared.reservation_id:
            return 0
        amount = 0
        if prepared.meter:
            resolved, usage = prepared.meter
            amount = credits_for(resolved.name, usage.input_tokens or 0, usage.output_tokens or 0, resolved.weights)
        return await self.credit_service(db).settle(prepared.reservation_id, amount, commit=False)

    async def _complete(self, db: AsyncSession, prepared: PreparedTurn, turn: AgentTurn,
                        result: TurnResult, events: list,
                        charged: int, model_name: str | None, context: dict[str, int] | None = None) -> None:
        turn.status = "COMPLETED"
        turn.model = model_name
        turn.credits_charged = charged
        turn.answer = result.answer
        turn.capability_id = result.capability_id
        turn.model_messages = ModelMessagesTypeAdapter.dump_python(result.new_messages, mode="json")
        turn.events = events
        turn.input_tokens = result.input_tokens
        turn.output_tokens = result.output_tokens
        if context:
            turn.context_tokens, turn.context_limit = context["tokens"], context["limit"]
        turn.finished_at = utcnow()
        session = await db.get(AgentSession, prepared.session_id)
        session.last_capability_id = result.capability_id or session.last_capability_id
        session.updated_at = utcnow()
        if prepared.stage_terminal:
            prepared.stage_terminal(db, events[-1])
        await db.commit()
        label = result.capability_id or "none"
        TOKENS.labels(label, "input").inc(result.input_tokens)
        TOKENS.labels(label, "output").inc(result.output_tokens)

    async def _fail(self, db: AsyncSession, prepared: PreparedTurn, code: str, detail: str, retryable: bool | None,
                    *, resets_at: str | None = None):
        await db.rollback()
        status = {"CONTEXT_CHANGED": 409, "CONTEXT_LIMIT": 413, "AGENT_EXECUTION_FAILED": 502, "LLM_UNAVAILABLE": 503, "INTERNAL_ERROR": 500,
                  "MODEL_KEY_INVALID": 409, "MODEL_KEY_LIMIT": 429, "QUOTA_EXCEEDED": 429,
                  "DRAFT_CREDITS_EXHAUSTED": 429}.get(code, 400)
        event = _event("error", problem_detail_body(status, code, detail, CHAT_INSTANCE, bool(retryable), resets_at=resets_at))
        turn = await self._lock_running(db, prepared.turn_id)
        if turn is not None:
            turn.status = "FAILED"
            turn.error_code = code
            event["data"]["retryAllowed"] = await _retry_allowed(db, turn, prepared.persona, code)
            turn.finished_at = utcnow()
            if code == "DRAFT_CREDITS_EXHAUSTED":
                prepared.meter = None
            turn.credits_charged = await self._charge(db, prepared)
            if prepared.stage_terminal:
                prepared.stage_terminal(db, event)
            await db.commit()
        return event


async def _retry_allowed(db: AsyncSession, turn: AgentTurn, persona: Persona, code: str | None) -> bool:
    if persona is not Persona.LEARNER or code not in {"LLM_UNAVAILABLE", "MODEL_KEY_LIMIT"}:
        return False
    if not turn.client_request_id or not turn.request_fingerprint:
        return False
    if await db.scalar(select(AgentTurn.id).where(
        AgentTurn.session_id == turn.session_id, AgentTurn.id != turn.id,
        (AgentTurn.created_at > turn.created_at) | (AgentTurn.retry_of_turn_id == turn.id)
    ).limit(1)):
        return False
    return not await db.scalar(select(AgentTurnEvent.turn_id).where(
        AgentTurnEvent.turn_id == turn.id,
        AgentTurnEvent.event.in_(["action_required", "changed", "permission", "artifact", "draft_change", "style_changed"])
    ).limit(1))


def _for_model(request: ChatRequest) -> str:
    """The message as the model reads it: an approval names the outline, so the model knows which one to write."""
    if request.approve:
        return f"[The instructor approved outline {request.approve}]\n{request.message}"
    return request.message


def _event(name: str, data: dict[str, Any]) -> dict[str, Any]:
    return {"event": name, "data": data}


def _draft_view(action: PendingAction) -> dict[str, Any]:
    return {"id": action.id, "type": action.type, "status": action.status, "version": action.version, "payload": action.payload,
            "preview": action.preview, "expiresAt": action.expires_at.isoformat()}


def compaction_view(result: Compaction) -> dict[str, Any]:
    return {"summary": result.summary, "compactedMessages": result.compacted_messages, "summaryTurnId": result.summary_turn_id,
            "contextTokens": result.context_tokens, "contextLimit": result.context_limit, **settings.context_thresholds()}


def _compacted_event(result: Compaction) -> dict[str, Any]:
    return _event("compacted", compaction_view(result))
