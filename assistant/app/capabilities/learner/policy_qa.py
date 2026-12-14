from typing import Any

from pydantic_ai import FunctionToolset, RunContext

from app.agent import citations
from app.agent.deps import AgentDeps
from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.agent.turns import called
from app.core.config import settings
from app.knowledge.embedder import EmbeddingError
from app.llm.gateway import ModelTier


async def knowledge_search_policy(ctx: RunContext[AgentDeps], question: str) -> dict[str, Any]:
    """Search CINX policies (refunds, payments, certificates, accounts, terms) for passages that answer a question.

    Args:
        question: The learner's question, rephrased as a short search query in their language.
    """
    try:
        passages = await ctx.deps.search_knowledge(question, "POLICY", 5)
    except EmbeddingError:
        return {"error": "Policy search is unavailable right now. Tell the user to try again later."}
    return {
        "question": question,
        "passages": [
            {"title": p.title, "url": _absolute(p.source_url), "text": p.content, "score": p.score}
            for p in passages
        ],
    }


def _absolute(url: str | None) -> str | None:
    if not url or url.startswith("http"):
        return url
    return f"{settings.WEB_APP_BASE_URL.rstrip('/')}{url}"


def _searched_before_answering(turn, deps) -> str | None:
    if called(turn, {"knowledge_search_policy"}):
        return None
    return "Answer policy questions only from knowledge_search_policy results. Call it now."


toolset = FunctionToolset([knowledge_search_policy], id="learner.policy_qa")

policy_qa = registry.register(
    Capability(
        id="learner.policy_qa",
        examples=("chính sách hoàn tiền", "được hoàn tiền không", "phương thức thanh toán",
                  "trả bằng MoMo VNPay thẻ", "điều kiện nhận chứng chỉ", "hoá đơn điện tử gửi đâu",
                  "huỷ gói đăng ký tháng", "refund policy", "payment methods", "certificate requirements",
                  "lỗi thanh toán", "tài khoản và mật khẩu", "quy định sử dụng tài khoản",
                  "chuyển khoá học cho người khác", "account rules"),
        persona=Persona.LEARNER,
        title="Answer policy questions",
        description="Explain CINX rules on refunds, payments, certificates, accounts and terms, with the source.",
        instructions=(
            "Answer only from the passages knowledge_search_policy returns, and name the policy with its link. "
            "If no passage answers the question, say you could not find it in CINX policies and suggest contacting "
            "support; never fill the gap from general knowledge. Quote numbers and deadlines exactly."
        ),
        toolset=toolset,
        placements=frozenset({Placement.HOME.value, Placement.COURSE_PAGE.value, Placement.LEARNING_PATH.value,
                              Placement.LESSON_PLAYER.value}),
        model_tier=ModelTier.FAST,
        daily_quota=50,
        eval_suite="evals/capabilities/learner_policy_qa",
        completion_check=_searched_before_answering,
        answer_check=citations.checker(citations.URL),
    )
)
