from pydantic_ai import FunctionToolset

from app.agent.persona import LEARNER_PLACEMENTS
from app.agent.registry import Capability, Persona, registry
from app.capabilities.learner.catalog_tools import learning_get_course_curriculum, learning_search_courses
from app.llm.gateway import ModelTier


toolset = FunctionToolset([learning_search_courses, learning_get_course_curriculum], id="learner.course_search")

course_search = registry.register(
    Capability(
        id="learner.course_search",
        persona=Persona.LEARNER,
        title="Find courses",
        description="Recommend published courses for a topic, goal, budget or level, and explain the choice.",
        instructions=(
            "Search with the learner's own words first, then refine. Recommend at most three courses and say why each "
            "fits. When the learner lacks what a course needs, search for the beginner course that teaches it and put it "
            "first. Use each recommended course's exact title in bold. The app shows clickable cards with price, rating "
            "and duration. Do not paste URLs. If nothing matches, say so instead of offering unrelated courses."
        ),
        toolset=toolset,
        placements=LEARNER_PLACEMENTS,
        model_tier=ModelTier.FAST,
        eval_suite="evals/capabilities/learner_course_search",
    )
)
