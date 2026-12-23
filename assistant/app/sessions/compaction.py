"""Compaction: the earlier part of a long conversation becomes a summary the model reads instead of those turns.

The fast model writes the summary; it is charged like a turn. The last `AGENT_COMPACT_KEEP_TURNS` turns stay
verbatim, so the conversation still reads naturally right after.
"""

import json
import uuid
from collections.abc import Callable
from dataclasses import dataclass

from pydantic_ai import Agent, RunUsage
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent import prompts
from app.agent.registry import Persona
from app.billing.credits import CreditService, credits_for
from app.core.config import settings
from app.llm.context_window import ContextWindows, context_windows
from app.llm.budget import BudgetModel
from app.llm.gateway import ModelTier, model_for, model_settings
from app.sessions.entities import AgentSession, AgentTurn

# a summary of a few dozen turns costs a handful of credits; this caps a runaway one
COMPACT_CREDIT_CAP = 20
# each folded turn is cut to this many characters per side before it reaches the summariser
TURN_CHARS = 2000

_summariser = Agent(output_type=str, instructions=prompts.COMPACT)


@dataclass
class Compaction:
    summary: str
    compacted_messages: int
    # the last folded turn; the thread shows its divider right after it
    summary_turn_id: str
    # an estimate (about four characters a token) until the next turn reports the real figure
    context_tokens: int
    context_limit: int


async def turns_after_summary(db: AsyncSession, session: AgentSession, limit: int | None = None) -> list[AgentTurn]:
    """The completed turns the model still reads verbatim, oldest first; `limit` keeps only the newest ones."""
    query = select(AgentTurn).where(AgentTurn.session_id == session.id, AgentTurn.status == "COMPLETED")
    if session.context_reset_at:
        query = query.where(AgentTurn.created_at > session.context_reset_at)
    if session.summary_turn_id:
        folded = await db.get(AgentTurn, session.summary_turn_id)
        if folded is not None:
            query = query.where(AgentTurn.created_at > folded.created_at)
    query = query.order_by(AgentTurn.created_at.desc())
    if limit is not None:
        query = query.limit(limit)
    return list(reversed((await db.scalars(query)).all()))


def _transcript(summary: str | None, turns: list[AgentTurn]) -> str:
    parts = [f"Summary so far:\n{summary}"] if summary else []
    for turn in turns:
        parts.append(f"User: {turn.user_message[:TURN_CHARS]}\nAssistant: {(turn.answer or '')[:TURN_CHARS]}")
    return "\n\n".join(parts)


def _replayed_chars(turns: list[AgentTurn]) -> int:
    """Characters the history replays to the model: prompts, answers, tool calls and returns, not instructions or thinking."""
    total = 0
    for turn in turns:
        for message in turn.model_messages or []:
            for part in message.get("parts", []):
                if part.get("part_kind") == "thinking":
                    continue
                for value in (part.get("content"), part.get("args")):
                    if value is not None:
                        total += len(value if isinstance(value, str) else json.dumps(value, ensure_ascii=False))
    return total


def _estimate(old_summary: str | None, summary: str, folded: list[AgentTurn], kept: list[AgentTurn]) -> int:
    """The last turn's real context, less what was folded, plus the new summary (about four characters a token)."""
    last = kept[-1].context_tokens if kept else None
    if last is None:
        return (len(summary) + _replayed_chars(kept)) // 4
    removed = (len(old_summary or "") + _replayed_chars(folded)) // 4
    return max(0, last - removed) + len(summary) // 4


class Compactor:
    def __init__(self, model_resolver=model_for, credit_service: Callable[[AsyncSession], CreditService] = CreditService,
                 windows: ContextWindows = context_windows):
        self.model_resolver = model_resolver
        self.credit_service = credit_service
        self.windows = windows

    async def compact(self, db: AsyncSession, session: AgentSession, user_id: str, resolved=None) -> Compaction | None:
        """Fold all but the last kept turns into the session's summary; None when there is nothing to fold.

        `resolved` is the catalog's model for this conversation; without it the fast model writes the summary.
        """
        reset_at = session.context_reset_at
        turns = await turns_after_summary(db, session)
        keep = settings.AGENT_COMPACT_KEEP_TURNS
        if len(turns) <= keep:
            return None
        folded, kept = turns[:-keep] if keep else turns, turns[-keep:] if keep else []
        model = resolved.model if resolved else self.model_resolver(ModelTier.FAST)
        window = (resolved.context_window if resolved else None) or await self.windows.limit(
            (resolved.name if resolved else None) or settings.LLM_DEFAULT_MODEL)
        model = BudgetModel(model, window)
        reservation = None
        # a summary written on the user's own key is not charged, like the turn it belongs to
        if session.persona != Persona.ADMIN.value and not (resolved and resolved.own_key):
            reservation = str(uuid.uuid4())
            credits = self.credit_service(db)
            await credits.reserve(user_id, reservation, COMPACT_CREDIT_CAP)
        usage = RunUsage()
        try:
            result = await _summariser.run(_transcript(session.summary, folded), model=model,
                                           model_settings=(resolved.settings if resolved else None) or model_settings(), usage=usage)
        finally:
            if reservation:
                # a summariser that never reached the model costs nothing
                spent = (usage.input_tokens or 0) + (usage.output_tokens or 0)
                name = resolved.name if resolved else getattr(model, "model_name", "unknown")
                weights = resolved.weights if resolved else None
                charge = credits_for(name, usage.input_tokens or 0, usage.output_tokens or 0, weights) if spent else 0
                await self.credit_service(db).settle(reservation, charge)
        await db.refresh(session, with_for_update=True)
        if session.context_reset_at != reset_at:
            await db.rollback()
            return None
        old_summary = session.summary
        session.summary = result.output.strip()
        session.summary_turn_id = folded[-1].id
        session.compacted_messages = (session.compacted_messages or 0) + 2 * len(folded)
        await db.commit()
        # a picked model writes its own summary, so its window is the conversation's; auto keeps the last turn's model
        picked = resolved.context_window if resolved and resolved.choice.ref != "auto" else None
        limit = picked or await self.windows.limit((kept[-1].model if kept else None) or settings.LLM_DEFAULT_MODEL)
        return Compaction(session.summary, session.compacted_messages, session.summary_turn_id, _estimate(old_summary, session.summary, folded, kept), limit)
