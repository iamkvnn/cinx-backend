from collections.abc import Callable

from sqlalchemy.ext.asyncio import AsyncSession

from app.actions.entities import PendingAction
from app.actions.service import ActionService, now
from app.actions.types import ActionStatus, ActionTypeRegistry, action_types
from app.core.config import settings
from app.core.metrics import ACTIONS
from app.tools.http import LEARNING, ServiceClient, ToolHttpError, service_client


class ActionExecutor:
    """Claim one approval once. A lost response requires a read at the destination."""

    def __init__(
        self,
        session_factory: Callable[[], AsyncSession],
        client: ServiceClient = service_client,
        types: ActionTypeRegistry = action_types,
    ):
        self.session_factory = session_factory
        self.client = client
        self.types = types

    async def execute(self, action_id: str, approver_token: str | None, version: int | None = None) -> str:
        async with self.session_factory() as db:
            action = await db.get(PendingAction, action_id, with_for_update=True)
            if action is None:
                raise ValueError(f"Pending action {action_id} not found")
            if version is not None and version != action.version:
                return "REAPPROVAL_REQUIRED"
            if action.status != ActionStatus.APPROVED.value:
                return action.status
            if approver_token is None:
                # Recovered after a restart: the approver's token was never stored, so ask again.
                return await self._finish(db, action, ok=False, code="REAPPROVAL_REQUIRED",
                                          detail="The approval was interrupted; approve the action again")
            action.status = ActionStatus.EXECUTING.value
            await db.commit()
            action_type = self.types.get(action.type)
            payload = action_type.payload_model.model_validate(action.payload)
            try:
                result = await action_type.execute(payload, action.idempotency_key, approver_token, self.client)
            except ToolHttpError as exc:
                if exc.retryable:
                    return await self.reconcile(db, action, approver_token)
                return await self._finish(db, action, ok=False, code=exc.code, detail=exc.detail)
            return await self._finish(db, action, ok=True, result=result)

    async def reconcile(self, db, action, token):
        if action.type == "learning_path.create" and token:
            try:
                path = await self.client.request(LEARNING, "GET", "/api/v1/learning/paths/by-operation", token,
                                                 params={"operationId": action.idempotency_key})
            except ToolHttpError:
                path = None
            if isinstance(path, dict) and path.get("id"):
                return await self._finish(db, action, ok=True, result={
                    "learningPathId": path["id"], "status": path.get("status"),
                    "url": f"{settings.WEB_APP_BASE_URL.rstrip('/')}/learning-paths/{path['id']}",
                })
        if action.error_code == "RECONCILIATION_REQUIRED":
            return action.status
        return await self._finish(db, action, ok=False, code="RECONCILIATION_REQUIRED",
                                  detail="Check the destination before repeating this operation")

    async def fail(self, action_id: str, code: str, detail: str) -> str:
        async with self.session_factory() as db:
            action = await db.get(PendingAction, action_id, with_for_update=True)
            if action is None or action.status not in (ActionStatus.APPROVED.value, ActionStatus.EXECUTING.value):
                return action.status if action else ActionStatus.FAILED.value
            return await self._finish(db, action, ok=False, code=code, detail=detail)

    async def _finish(self, db: AsyncSession, action: PendingAction, *, ok: bool, result: dict | None = None,
                      code: str | None = None, detail: str | None = None) -> str:
        service = ActionService(db, types=self.types)
        action.status = (ActionStatus.EXECUTED if ok else ActionStatus.FAILED).value
        action.result = result
        action.error_code = code
        action.error_detail = detail
        action.executed_at = now()
        service.audit(action, action.status, action.decided_by or "system", outcome=code or "OK", detail=detail)
        service.announce(action)
        await db.commit()
        ACTIONS.labels(action.type, "executed" if ok else "failed").inc()
        return action.status
