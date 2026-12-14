"""One model call that returns a schema, on whatever model the turn runs on.

The schema is sent natively first. A provider that refuses it, or ignores it, gets the schema in the prompt instead,
and that is remembered per model: a user's own key can point anywhere, so no mode is fixed in configuration.
"""

from typing import Any

from pydantic import BaseModel
from pydantic_ai import Agent, NativeOutput, PromptedOutput
from pydantic_ai.exceptions import ModelHTTPError, UnexpectedModelBehavior, UserError
from pydantic_ai.models import Model

# statuses that say something about the key or the load, not about the output mode
NOT_ABOUT_THE_MODE = frozenset({401, 402, 403, 408, 429})
_prompted: set[tuple[str, str | None, str]] = set()


async def ask[Schema: BaseModel](model: Model, schema: type[Schema], instructions: str, prompt: str,
                                 **run_kwargs: Any) -> Schema:
    key = (model.system, model.base_url, model.model_name)
    if key not in _prompted:
        try:
            return await _run(model, NativeOutput(schema), instructions, prompt, run_kwargs)
        except ModelHTTPError as exc:
            if not 400 <= exc.status_code < 500 or exc.status_code in NOT_ABOUT_THE_MODE:
                raise
        except (UserError, UnexpectedModelBehavior):
            pass
    answer = await _run(model, PromptedOutput(schema), instructions, prompt, run_kwargs)
    _prompted.add(key)
    return answer


async def _run(model, output_type, instructions, prompt, run_kwargs):
    agent = Agent(output_type=output_type, retries=1, instructions=instructions)
    return (await agent.run(prompt, model=model, **run_kwargs)).output
