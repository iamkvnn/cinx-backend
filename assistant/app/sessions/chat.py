"""One chat turn: checks that must fail as HTTP errors first, then the streamed agent run."""

import json
import logging
import time
import uuid
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from functools import partial
from typing import Any, Literal

import anyio
from pydantic import BaseModel, Field
from pydantic_ai import ModelMessagesTypeAdapter, RunUsage, UsageLimitExceeded
from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.actions.entities import PendingAction
from app.actions.service import ActionService, payload_hash
from app.agent import modes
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
from app.llm.context_window import ContextWindows, context_windows
from app.llm.gateway import ModelTier, model_for
from app.memory.actions import MEMORY_SAVE
from app.models.errors import KEY_INVALID, key_failure, provider_said
from app.models.service import AUTO, OWN_KEY, Choice, ModelCatalog, Resolved
from app.memory.service import MemoryService
from app.security.auth import RequestUser
from app.sessions.compaction import Compaction, Compactor, turns_after_summary
from app.sessions.entities import AdminToolAudit, AgentSession, AgentTurn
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
    context: PageContext = Field(default_factory=PageContext)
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


def utcnow() -> datetime:
    return datetime.now(timezone.utc)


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
        self.embedder = embedder
        self.windows = windows
        self.compactor = compactor or Compactor(model_resolver, credit_service, windows)
        self.session_factory = session_factory
        self.capabilities = capabilities
        self.client = client
        self.model_resolver = model_resolver
        self.credit_service = credit_service

    async def prepare(self, db: AsyncSession, user: RequestUser, request: ChatRequest, idempotency_key: str) -> PreparedTurn:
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

        session = await self._session(db, user, persona, request)
        existing = (
            await db.scalars(
                select(AgentTurn).where(AgentTurn.session_id == session.id, AgentTurn.idempotency_key == idempotency_key)
            )
        ).one_or_none()
        mode = request.mode.value if request.mode else None
        if existing and existing.status == "COMPLETED":
            if existing.user_message != request.message or existing.mode != mode:
                raise ProblemDetailException(409, "IDEMPOTENCY_KEY_REUSED", "This key was used for another message")
            return PreparedTurn(existing.id, session.id, persona, request, available, None, replay=existing.events or [])
        if existing and existing.status == "RUNNING":
            raise ProblemDetailException(409, "SESSION_BUSY", "This message is still being answered", retryable=True)
        await self._ensure_idle(db, session.id)

        choice = await self._choice(db, user, session, request)
        turn = existing or AgentTurn(id=str(uuid.uuid4()), session_id=session.id, idempotency_key=idempotency_key)
        # the admin copilot is not metered for now (plan GĐ3-a), and a turn on the user's own key costs no credits
        turn.reservation_id = None if persona is Persona.ADMIN or choice.billing == OWN_KEY else str(uuid.uuid4())
        if turn.reservation_id:
            # Held in the same transaction as the turn: no credits, no turn row.
            credits = self.credit_service(db)
            await credits.reserve(user.user_id, turn.reservation_id, settings.AGENT_TURN_CREDIT_CAP, commit=False)
        turn.status = "RUNNING"
        turn.user_message = request.message
        turn.mode = mode
        turn.context = request.context.model_dump(exclude_none=True)
        if request.attachments:
            turn.context["attachments"] = [ref.model_dump() for ref in request.attachments]
        turn.error_code = None
        turn.credits_charged = 0
        turn.created_at = utcnow()
        db.add(turn)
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
            compacted = await self._auto_compact(db, user, prepared.session_id, ref)
            if compacted:
                yield _compacted_event(compacted)
            deps = self._deps(db, user, prepared)
            deps.attachments = list(prepared.request.attachments)
            answered = await self._answered_cards(db, prepared)
            deps.summary = (await db.get(AgentSession, prepared.session_id)).summary
            deps.session_actions = await self._session_actions(db, prepared.session_id)
            if prepared.persona is Persona.LEARNER and await MemoryService(db).consented(user.user_id):
                deps.memory_enabled = True
                deps.memories = [f"{m.kind}: {m.text}" for m in await MemoryService(db).for_prompt(user.user_id)]
                await db.commit()
            if prepared.preselected and await deps.admit(prepared.preselected):
                deps.selected = prepared.preselected
                deps.admitted.add(prepared.preselected.id)
                # a mode the learner picked pins the tutor: the model may not switch capability
                deps.preloaded = prepared.request.mode is not None
            tier = deps.selected.model_tier if deps.selected else ModelTier.DEFAULT
            catalog = self.catalog(db)
            try:
                resolved = await catalog.resolve(user.user_id, ref, tier, self.model_resolver, prepared.request.effort)
            except ProblemDetailException as exc:
                # the key was refused or removed between the request and here: nothing ran, nothing is held
                yield await self._fail(db, prepared, exc.code, exc.detail, exc.retryable)
                return
            model = resolved.model
            usage = RunUsage()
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
                    run = partial(stream_lanes, embedder=self.embedder or Embedder())
                    async for item in run(_for_model(prepared.request), deps, await self._history(db, prepared.session_id),
                                          model, usage, resolved.settings):
                        if isinstance(item, TurnResult):
                            charged = await self._charge(db, prepared, resolved, usage)
                            model_name = resolved.name
                            context = None
                            if item.context_tokens is not None:
                                limit = resolved.context_window or await self.windows.limit(model_name or settings.LLM_DEFAULT_MODEL)
                                context = {"tokens": item.context_tokens, "limit": limit}
                            done = _event("done", {"answer": item.answer, "capabilityId": item.capability_id,
                                                   "credits": charged, "billing": resolved.choice.billing,
                                                   **({"context": context} if context else {})})
                            recorded.append(done)
                            await self._complete(db, prepared, item, recorded, charged, model_name, context)
                            outcome = "completed"
                            yield done
                        else:
                            if item["event"] != "text_delta":
                                recorded.append(item)
                            if prepared.persona is Persona.ADMIN:
                                await self._audit_admin_tool(db, user, deps, item, tool_inputs)
                            yield item
            except ProblemDetailException as exc:
                yield await self._fail(db, prepared, exc.code, exc.detail, exc.retryable)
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
                if outcome != "completed":
                    # A failed turn pays for the tokens it used; one that never reached the model pays nothing.
                    charged = await self._charge(db, prepared, resolved, usage)
                    turn = await db.get(AgentTurn, prepared.turn_id)
                    if turn is not None and charged:
                        turn.credits_charged = charged
                        await db.commit()
                capability = deps.selected.id if deps.selected else "none"
                TURNS.labels(prepared.persona.value, capability, outcome).inc()
                TURN_SECONDS.labels(prepared.persona.value).observe(time.monotonic() - started)
                if prepared.request.mode:
                    TUTOR_MODE_TURNS.labels(prepared.request.mode.value, outcome).inc()

    def _deps(self, db: AsyncSession, user: RequestUser, prepared: PreparedTurn) -> AgentDeps:
        governance = GovernanceService(db, self.capabilities)
        holder: dict[str, AgentDeps] = {}

        async def propose(type_id: str, payload: dict[str, Any]) -> dict[str, Any]:
            capability = holder["deps"].selected
            if capability is None:
                raise ValueError("No capability selected")
            action = await ActionService(db).propose(
                type_id=type_id, payload=payload, actor=user, persona=prepared.persona.value,
                capability_id=capability.id, allowed_types=capability.action_types, session_id=prepared.session_id,
            )
            return {
                "status": "PENDING_APPROVAL",
                "note": "Nothing is saved yet. Tell the user it is waiting for their approval in the panel.",
                "pendingAction": {"id": action.id, "type": action.type, "version": action.version,
                                  "preview": action.preview, "expiresAt": action.expires_at.isoformat()},
            }

        async def propose_memory(kind: str, text: str) -> dict[str, Any]:
            action = await ActionService(db).propose(
                type_id=MEMORY_SAVE, payload={"kind": kind, "text": text}, actor=user, persona=prepared.persona.value,
                capability_id="learner.memory", allowed_types=frozenset({MEMORY_SAVE}), session_id=prepared.session_id,
            )
            return {
                "status": "PENDING_APPROVAL",
                "note": "Nothing is remembered yet. The learner approves or dismisses it in the panel.",
                "pendingAction": {"id": action.id, "type": action.type, "version": action.version,
                                  "preview": action.preview, "expiresAt": action.expires_at.isoformat()},
            }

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

        deps = AgentDeps(
            user=user, persona=prepared.persona, placement=prepared.request.placement,
            context=prepared.request.context, session_id=prepared.session_id, available=prepared.available,
            client=self.client, admit=lambda capability: governance.consume_turn(user.user_id, capability),
            propose=propose,
            find_draft=find_draft,
            revise_draft=revise_draft,
            search_knowledge=lambda query, source, top_k, namespace=None: KnowledgeService(db, self.embedder).search(
                query, source, top_k, namespace),
            propose_memory=propose_memory,
            lesson_drafts=AgentDraftAccess(db, self.client, user,
                                           model_ref=prepared.choice.ref if prepared.choice else None),
            shown_outline=lambda outline_id: self._shown_outline(db, prepared, outline_id),
            mode=prepared.request.mode,
            mode_step=prepared.mode_step,
        )
        holder["deps"] = deps
        return deps

    async def _session(self, db: AsyncSession, user: RequestUser, persona: Persona, request: ChatRequest) -> AgentSession:
        if request.sessionId:
            session = await db.get(AgentSession, request.sessionId)
            if session is None or session.user_id != user.user_id:
                raise ProblemDetailException(404, "RESOURCE_NOT_FOUND", "Session not found")
            if session.persona != persona.value:
                raise ProblemDetailException(409, "CONFLICT", "This session belongs to another assistant persona")
            return session
        session = AgentSession(
            id=str(uuid.uuid4()), user_id=user.user_id, persona=persona.value, placement=request.placement.value,
            title=request.message[:120], created_at=utcnow(), updated_at=utcnow(),
            course_id=request.context.courseId if persona is Persona.INSTRUCTOR else None,
        )
        db.add(session)
        await db.flush()
        return session

    async def _ensure_idle(self, db: AsyncSession, session_id: str) -> None:
        # A turn older than twice the longest deadline died with its process; it no longer holds the session.
        stale_before = utcnow() - timedelta(seconds=2 * turn_deadline(self.capabilities.all()))
        running = (
            await db.scalars(select(AgentTurn).where(AgentTurn.session_id == session_id, AgentTurn.status == "RUNNING"))
        ).all()
        for turn in running:
            created = turn.created_at if turn.created_at.tzinfo else turn.created_at.replace(tzinfo=timezone.utc)
            if created > stale_before:
                raise ProblemDetailException(409, "SESSION_BUSY", "The assistant is still answering", retryable=True)
            turn.status = "FAILED"
            turn.error_code = "ABANDONED"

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
        recent = await db.scalars(select(AgentTurn.events)
                                  .where(AgentTurn.session_id == prepared.session_id, AgentTurn.id != prepared.turn_id)
                                  .order_by(AgentTurn.created_at.desc())
                                  .limit(settings.AGENT_HISTORY_MESSAGES // 2))
        # oldest first, so a later card of the same id wins as before
        return {event["data"]["id"]: event["data"] for events in reversed(recent.all()) for event in events or []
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
        turns = [ModelMessagesTypeAdapter.validate_python(turn.model_messages or [])
                 for turn in await turns_after_summary(db, session, limit=settings.AGENT_HISTORY_MESSAGES // 2)]
        return [message for turn in turns for message in turn]

    async def _choice(self, db: AsyncSession, user: RequestUser, session: AgentSession, request: ChatRequest) -> Choice:
        """The model of this conversation: the one just picked, else the session's, else the user's last pick."""
        catalog = self.catalog(db)
        asked = request.model or session.model_ref or await catalog.preference(user.user_id)
        choice = await catalog.choose(user.user_id, asked)
        # a model that is gone is reported once: the session moves to auto with it
        session.model_ref = choice.ref
        if request.model:
            await catalog.remember(user.user_id, choice.ref)
        return choice

    async def _auto_compact(self, db: AsyncSession, user: RequestUser, session_id: str, ref: str = AUTO) -> Compaction | None:
        """Compact before a turn once the last one filled AGENT_COMPACT_AT of the window; a failure only skips it."""
        last = (await db.scalars(
            select(AgentTurn)
            .where(AgentTurn.session_id == session_id, AgentTurn.status == "COMPLETED")
            .order_by(AgentTurn.created_at.desc())
            .limit(1)
        )).one_or_none()
        if last is None or not last.context_tokens or not last.context_limit:
            return None
        if last.context_tokens < settings.AGENT_COMPACT_AT * last.context_limit:
            return None
        try:
            resolved = await self.catalog(db).resolve(user.user_id, ref, ModelTier.FAST, self.compactor.model_resolver)
            return await self.compactor.compact(db, await db.get(AgentSession, session_id), user.user_id, resolved)
        except (ProblemDetailException, ModelAPIError, UnexpectedModelBehavior) as exc:
            # no credits or no model: the turn still runs, on the windowed history
            logger.warning("Compaction skipped for session %s: %s", session_id, exc)
            await db.rollback()
            return None

    async def _charge(self, db: AsyncSession, prepared: PreparedTurn, resolved: Resolved, usage: RunUsage) -> int:
        if prepared.reservation_id is None:
            return 0
        credits = credits_for(resolved.name, usage.input_tokens or 0, usage.output_tokens or 0, resolved.weights)
        return await self.credit_service(db).settle(prepared.reservation_id, credits)

    async def _complete(self, db: AsyncSession, prepared: PreparedTurn, result: TurnResult, events: list,
                        charged: int, model_name: str | None, context: dict[str, int] | None = None) -> None:
        turn = await db.get(AgentTurn, prepared.turn_id)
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
        await db.commit()
        label = result.capability_id or "none"
        TOKENS.labels(label, "input").inc(result.input_tokens)
        TOKENS.labels(label, "output").inc(result.output_tokens)

    async def _fail(self, db: AsyncSession, prepared: PreparedTurn, code: str, detail: str, retryable: bool | None):
        await db.rollback()
        turn = await db.get(AgentTurn, prepared.turn_id)
        if turn is not None:
            turn.status = "FAILED"
            turn.error_code = code
            turn.finished_at = utcnow()
            await db.commit()
        status = {"AGENT_EXECUTION_FAILED": 502, "LLM_UNAVAILABLE": 503, "INTERNAL_ERROR": 500,
                  "MODEL_KEY_INVALID": 409, "MODEL_KEY_LIMIT": 429}.get(code, 400)
        return _event("error", problem_detail_body(status, code, detail, CHAT_INSTANCE, bool(retryable)))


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
            "contextTokens": result.context_tokens, "contextLimit": result.context_limit}


def _compacted_event(result: Compaction) -> dict[str, Any]:
    return _event("compacted", compaction_view(result))
