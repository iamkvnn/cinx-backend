"""Practice questions for a quiz, written by a background job (app/practice/) rather than in chat.

It has no placement and no tools, so the chat agent never offers it. It is registered so the admin kill switch lists
it and governs the jobs: switched off, no job starts, a running job stops and its pending questions expire.
"""

from pydantic_ai import FunctionToolset

from app.agent.registry import Capability, Persona, RiskTier, registry
from app.practice.service import PRACTICE_CAPABILITY, QUIZ_ADD_QUESTION


practice_items = registry.register(
    Capability(
        id=PRACTICE_CAPABILITY,
        persona=Persona.INSTRUCTOR,
        title="Write practice questions for a quiz",
        description="A background job writes one question per excerpt of the course's materials and videos; the "
                    "instructor approves each one.",
        instructions="",
        toolset=FunctionToolset(),
        placements=frozenset(),
        action_types=frozenset({QUIZ_ADD_QUESTION}),
        risk=RiskTier.MEDIUM,
        eval_suite="evals/practice.py",
    )
)
