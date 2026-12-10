"""CozX's proposal for a coding lab (statement, signature, reference solution, case inputs, hints), written by a
background job (app/lab_drafts/) rather than in chat.

It has no placement and no tools, so the chat agent never offers it, and it proposes only: the Studio applies a draft
through learning's authoring API (BR-LAB-12). It is registered so the admin kill switch lists it and governs the drafts.
"""

from pydantic_ai import FunctionToolset

from app.agent.registry import Capability, Persona, RiskTier, registry
from app.lab_drafts.service import LAB_DRAFT_CAPABILITY


lab_draft = registry.register(
    Capability(
        id=LAB_DRAFT_CAPABILITY,
        persona=Persona.INSTRUCTOR,
        title="Draft a coding lab",
        description="From a short description and a language, proposes a statement, a reference solution, test inputs "
                    "and hints; the instructor reviews it and applies it in the Studio.",
        instructions="",
        toolset=FunctionToolset(),
        placements=frozenset(),
        risk=RiskTier.LOW,
        eval_suite="evals/lab_draft.py",
    )
)
