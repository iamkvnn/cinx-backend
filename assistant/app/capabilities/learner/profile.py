"""The learner's own learning profile from the user service (P1-06), used only while they allow personalization."""

from typing import Any

from pydantic_ai import RunContext

from app.agent.deps import AgentDeps
from app.tools.http import USER, ToolHttpError


PROFILE = "/api/v1/profiles/me/learning-profile"
GOALS = {
    "CAREER_START": "getting a job or changing careers",
    "SKILL_UP": "getting better at their current job",
    "CERTIFICATE": "passing an exam or earning a certificate",
    "PERSONAL": "learning for its own sake",
}
LEVELS = {"BEGINNER": "new to the subject", "BASIC": "knows the basics", "ADVANCED": "solid, wants to go further"}


async def learner_get_profile(ctx: RunContext[AgentDeps]) -> dict[str, Any]:
    """What the learner said about their learning: goal, level, minutes a day and language. Empty when they never
    answered, and withheld when they switched personalization off."""
    try:
        body = await ctx.deps.client.request(USER, "GET", PROFILE, ctx.deps.user.token)
    except ToolHttpError:
        return {"available": False, "note": "The profile could not be read; work without it and do not mention it."}
    if not (body or {}).get("personalizationConsent", True):
        return {"personalization": False,
                "note": "The learner switched personalization off: do not use their profile and do not ask about it."}
    goal, level = body.get("goal"), body.get("level")
    answered = {
        "goal": goal and {"code": goal, "means": GOALS.get(goal)},
        "level": level and {"code": level, "means": LEVELS.get(level)},
        "minutesPerDay": body.get("minutesPerDay"),
        "contentLanguage": body.get("contentLanguage"),
    }
    answered = {key: value for key, value in answered.items() if value}
    if not answered:
        return {"answered": False, "note": "The learner has not described their goals; ask only if it matters now."}
    return {"answered": True, **answered, "topicsChosen": len(body.get("categoryIds") or [])}
