"""Durable execution of approved actions with DBOS.

The workflow input contains an action id and an opaque approval id. Tokens never
leave memory. Startup reconciles interrupted approvals before DBOS resumes them.
"""

import uuid

from dbos import DBOS, SetWorkflowID

from app.actions.execution import ActionExecutor
from app.core.database import SessionLocal


_executor = ActionExecutor(SessionLocal)
_tokens: dict[str, tuple[str, int | None]] = {}


@DBOS.step()
async def execute_step(action_id: str, approval_id: str | None = None) -> str:
    approval = _tokens.get(approval_id) if approval_id else None
    if approval is None:
        # A recovered workflow must never claim a newer approval's token.
        return "REAPPROVAL_REQUIRED"
    return await _executor.execute(action_id, *approval)


@DBOS.step()
async def fail_step(action_id: str) -> str:
    return await _executor.fail(action_id, "RECONCILIATION_REQUIRED", "The destination has not confirmed this operation")


@DBOS.workflow()
async def execute_action_workflow(action_id: str, approval_id: str | None = None) -> str:
    try:
        return await execute_step(action_id, approval_id)
    except Exception:
        if approval_id not in _tokens:
            return "REAPPROVAL_REQUIRED"
        return await fail_step(action_id)


async def run_action(action_id: str, approver_token: str, version: int | None = None) -> None:
    """One workflow per approval. The domain still deduplicates by action.idempotency_key."""
    approval_id = str(uuid.uuid4())
    _tokens[approval_id] = (approver_token, version)
    try:
        with SetWorkflowID(f"action-{action_id}-{approval_id}"):
            handle = await DBOS.start_workflow_async(execute_action_workflow, action_id, approval_id)
        await handle.get_result()
    finally:
        _tokens.pop(approval_id, None)
