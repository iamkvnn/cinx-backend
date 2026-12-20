import unittest

from tests import support  # noqa: F401  registers capabilities


def capability(cid="learner.x", persona=None, **overrides):
    from pydantic_ai import FunctionToolset

    from app.agent.registry import Capability, Persona

    fields = dict(
        id=cid,
        persona=persona or Persona.LEARNER,
        title="X",
        description="x",
        instructions="x",
        toolset=FunctionToolset([]),
        placements=frozenset({"home"}),
    )
    fields.update(overrides)
    return Capability(**fields)


class CapabilityRegistryTest(unittest.TestCase):
    def test_rejects_duplicate_and_unnamespaced_ids(self):
        from app.agent.registry import CapabilityRegistry, Persona

        registry = CapabilityRegistry()
        registry.register(capability())
        with self.assertRaises(ValueError):
            registry.register(capability())
        with self.assertRaises(ValueError):
            registry.register(capability("admin.x", persona=Persona.LEARNER))

    def test_high_risk_candidate_cannot_be_on_by_default(self):
        from app.agent.registry import CapabilityRegistry, LegalClass

        registry = CapabilityRegistry()
        with self.assertRaises(ValueError):
            registry.register(capability(legal_class=LegalClass.HIGH_RISK_CANDIDATE))
        registry.register(capability(legal_class=LegalClass.HIGH_RISK_CANDIDATE, enabled_by_default=False))

    def test_available_filters_persona_placement_permission_and_switch(self):
        from app.agent.registry import CapabilityRegistry, Persona

        registry = CapabilityRegistry()
        registry.register(capability("learner.open"))
        registry.register(capability("learner.needs_perm", permissions=frozenset({"p.read"})))
        registry.register(capability("learner.elsewhere", placements=frozenset({"course_page"})))
        registry.register(capability("instructor.studio", persona=Persona.INSTRUCTOR))
        registry.register(capability("learner.off"))

        ids = {c.id for c in registry.available(Persona.LEARNER, "home", frozenset(), frozenset({"learner.off"}))}
        self.assertEqual(ids, {"learner.open"})
        ids = {c.id for c in registry.available(Persona.LEARNER, "home", frozenset({"p.read"}), frozenset())}
        self.assertEqual(ids, {"learner.open", "learner.needs_perm", "learner.off"})


class PlacementTest(unittest.TestCase):
    # TC-AI-01-01
    def test_persona_follows_page_and_needs_its_permission(self):
        from app.agent.persona import Placement, resolve_persona
        from app.agent.registry import Persona
        from app.core.problem import ProblemDetailException

        learner = support.user()
        self.assertIs(resolve_persona(learner, Placement.LESSON_PLAYER), Persona.LEARNER)
        with self.assertRaises(ProblemDetailException) as raised:
            resolve_persona(learner, Placement.INSTRUCTOR_STUDIO)
        self.assertEqual(raised.exception.status, 403)
        self.assertIs(Placement.ADMIN_MODERATION.persona, Persona.ADMIN)


if __name__ == "__main__":
    unittest.main()
