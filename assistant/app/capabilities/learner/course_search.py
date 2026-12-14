from pydantic_ai import FunctionToolset

from app.agent.persona import Placement
from app.agent.registry import Capability, Persona, registry
from app.capabilities.learner.catalog_tools import learning_get_course_curriculum, learning_search_courses
from app.llm.gateway import ModelTier


toolset = FunctionToolset([learning_search_courses, learning_get_course_curriculum], id="learner.course_search")

course_search = registry.register(
    Capability(
        id="learner.course_search",
        examples=("tìm khoá học về", "có khoá nào dạy", "gợi ý khoá học cho người mới", "find a course on",
                  "khoá nào tốt nhất", "so sánh các khoá học", "khoá học giá rẻ", "nên mua khoá nào",
                  "which course is best"),
        persona=Persona.LEARNER,
        title="Find courses",
        description="Recommend published courses for a topic, goal, budget or level, and explain the choice.",
        instructions=(
            "Search with the learner's own words first, then refine. Recommend at most three courses and say why each "
            "fits. When the learner lacks what a course needs, search for the beginner course that teaches it and put it "
            "first. Give each course's link. If nothing matches the topic, say so instead of offering unrelated courses."
        ),
        toolset=toolset,
        placements=frozenset({Placement.HOME.value, Placement.COURSE_PAGE.value, Placement.LEARNING_PATH.value}),
        model_tier=ModelTier.FAST,
        daily_quota=100,
        eval_suite="evals/capabilities/learner_course_search",
    )
)
