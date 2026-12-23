"""Read-only how-to help. A provider never chooses the role or knowledge namespace."""
from typing import Any, Literal

from pydantic_ai import FunctionToolset, RunContext

from app.agent import citations
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent import language
from app.agent.registry import Capability, Correction, Persona, registry
from app.agent.turns import called, returned
from app.capabilities.learner.policy_qa import knowledge_search_policy, policy_qa
from app.core.config import settings
from app.knowledge.embedder import EmbeddingError
from app.knowledge.guides import read_manifest
from app.llm.gateway import ModelTier


async def search_product_guides(ctx: RunContext[AgentDeps], question: str,
                                platform: Literal["web", "mobile"] | None = None) -> dict[str, Any]:
    """Find verified CINX UI steps. Override platform only when explicitly requested by the user."""
    deps = ctx.deps
    surface = "admin" if deps.persona is Persona.ADMIN else platform or deps.context.platform
    if not surface or (surface == "admin" and deps.persona is not Persona.ADMIN):
        return {"status": "ASK_PLATFORM", "passages": []}
    if not deps.search_knowledge:
        return {"status": "UNAVAILABLE", "passages": []}
    namespace = f"guide:{deps.persona.value}:{surface}"
    try:
        hits = await deps.search_knowledge(question, "PRODUCT_GUIDE", 4, namespace)
    except EmbeddingError:
        return {"status": "UNAVAILABLE", "passages": []}
    hits = [h for h in hits if h.revision and h.document_id.startswith(namespace + ":")]
    preferred = {
        Placement.LESSON_PLAYER: {"subtitles"},
        Placement.INSTRUCTOR_COURSE: {"materials", "reading"},
        Placement.ADMIN_COURSE_REVIEW: {"review"},
    }.get(deps.placement, set())
    hits.sort(key=lambda hit: hit.score + (0.03 if hit.document_id.rsplit(":", 1)[-1] in preferred else 0),
              reverse=True)
    return {"platform": surface, "screen": deps.placement.value, "status": "OK" if hits else "EMPTY",
            "passages": [{"id": hit.document_id, "revision": hit.revision, "segment": hit.ordinal,
                          "title": hit.title, "steps": hit.content} for hit in hits]}


async def search_guide_policy(ctx: RunContext[AgentDeps], question: str) -> dict[str, Any]:
    """Get policy evidence separately for a learner asking both how and whether they qualify."""
    deps = ctx.deps
    if policy_qa.id not in deps.available:
        return {"error": "Policy search unavailable here."}
    return await knowledge_search_policy(ctx, question)


def _verify(answer, messages):
    policies = [p.content for m in messages for p in m.parts if returned(p)
                and p.tool_name == "search_guide_policy" and isinstance(p.content, dict)]
    if policies and not any(p.get("passages") for p in policies):
        return Correction("No policy evidence. Do not claim eligibility.",
                          language.ELIGIBILITY)
    correction = citations.check(answer, messages, frozenset({citations.URL}))
    if correction:
        return correction
    urls = [hit.get("url") for result in policies for hit in result.get("passages", []) if hit.get("url")]
    if urls and not any(url in answer for url in urls):
        return Correction("Cite the exact URL of the policy you used.", language.POLICY_LINK.formatted(url=urls[0]))
    return None


def _checked(messages, deps) -> str | None:
    if not called(messages, {"search_product_guides"}):
        return "Look up the steps with search_product_guides before answering."
    return None


# the description names the guides there are, so a how-to question none of them covers is not sent here
GUIDES = [guide for guide in read_manifest() if guide.active]

for role in Persona:
    covered = "; ".join(dict.fromkeys(guide.title for guide in GUIDES if guide.role == role.value))
    name = f"{role.value}.product_guide"
    tools = [search_product_guides]
    if role is Persona.LEARNER:
        tools.append(search_guide_policy)
    registry.register(Capability(
        id=name, persona=role, title="CINX product help",
        description=f"Where to click in the CINX app to do it yourself, not doing it for them. Only for: {covered}.",
        placements=frozenset(p.value for p in Placement if p.persona is role),
        permissions=frozenset({"learning.course.review.any"}) if role is Persona.ADMIN else frozenset(),
        toolset=FunctionToolset(tools, id=name), completion_check=_checked, answer_check=_verify,
        model_tier=ModelTier.FAST, enabled_by_default=settings.PRODUCT_GUIDES_ENABLED,
        eval_suite=f"evals/capabilities/{role.value}_product_guide",
        instructions=(
            "Use search_product_guides every turn. Answer in brief numbered steps in the user's language. "
            "Use only relevant passages for the requested platform and role. Name the guide, never invent a link, "
            "button, permission or completion. A guide's [name](/path) is a link the user can press: keep it exactly as "
            "written, and never write a bare address. Do not expose internal IDs. If platform is unknown ask which one. "
            "If no matching steps are available say what cannot be verified. Never perform a change. "
            "For mixed learner questions, call search_guide_policy separately for rules and cite its policy URL."
        ),
    ))
