from typing import Literal

import anyio
from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field
from pydantic_ai.exceptions import ModelAPIError, UnexpectedModelBehavior
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import settings
from app.core.database import get_db
from app.core.metrics import REMINDER_TEXTS
from app.core.problem import ProblemDetailException
from app.governance.service import GovernanceService
from app.llm.gateway import ModelTier, model_for
from app.models.service import AUTO, ModelCatalog
from app.reminders.writer import REMINDER_CAPABILITY, ReminderRejected, write
from app.security.service_auth import ServiceCaller, service_caller


# not routed by the gateway: only learning's service account reaches it, with its own audience
router = APIRouter(prefix="/internal/reminders", tags=["assistant-internal"])
reminder_caller = service_caller(frozenset({"cinx-learning-service"}), "assistant.internal.reminder.write")

Reason = Literal["PLAN_SESSION_PENDING", "STREAK_AT_RISK", "REVIEWS_DUE", "DAILY_GOAL_PENDING", "INACTIVE"]


class ReminderTemplate(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    body: str = Field(min_length=1, max_length=500)


class ReminderTextRequest(BaseModel):
    reason: Reason
    facts: dict[str, str | int] = Field(default_factory=dict, max_length=10)
    template: ReminderTemplate


@router.post("/text")
async def write_reminder_text(
    request: ReminderTextRequest,
    db: AsyncSession = Depends(get_db),
    caller: ServiceCaller = Depends(reminder_caller),
):
    """The assistant's wording of a reminder learning chose; any refusal means learning sends its template."""
    if REMINDER_CAPABILITY in await GovernanceService(db).disabled_ids():
        REMINDER_TEXTS.labels(request.reason, "disabled").inc()
        raise ProblemDetailException(503, "CAPABILITY_DISABLED", "Reminder wording is switched off")
    facts = {key: value if isinstance(value, int) else value[:300] for key, value in request.facts.items()}
    # no learner started this: the platform's auto model for the fast tier, never anyone's own key
    model = (await ModelCatalog(db).resolve("", AUTO, ModelTier.FAST, model_for)).model
    try:
        with anyio.fail_after(settings.REMINDER_DEADLINE_SECONDS):
            text = await write(request.reason, facts, request.template.title, request.template.body, model)
    except TimeoutError as exc:
        REMINDER_TEXTS.labels(request.reason, "timeout").inc()
        raise ProblemDetailException(504, "LLM_TIMEOUT", "The model took too long", retryable=True) from exc
    except ReminderRejected as exc:
        REMINDER_TEXTS.labels(request.reason, "rejected").inc()
        raise ProblemDetailException(422, "REMINDER_REJECTED", f"The rewrite added {exc}") from exc
    except (ModelAPIError, UnexpectedModelBehavior) as exc:
        REMINDER_TEXTS.labels(request.reason, "failed").inc()
        raise ProblemDetailException(503, "LLM_UNAVAILABLE", "The AI model is unavailable", retryable=True) from exc
    REMINDER_TEXTS.labels(request.reason, "written").inc()
    return {"title": text.title, "body": text.body}
