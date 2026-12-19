package com.cinx.commerce.catalog.application;

import com.cinx.commerce.catalog.domain.FeatureDefinition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeatureRegistryValidatorTest {
    @Test
    void acceptsSaleableBooleanAndQuotaDefinitions() {
        FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("learning.subscription-catalog.access", "learning",
                        FeatureDefinition.ValueType.BOOLEAN, null, Set.of(), true, true,
                        Set.of("learning.lesson-content-read")),
                new FeatureDefinition("recommendation.agent.requests", "recommendation",
                        FeatureDefinition.ValueType.QUOTA, "REQUEST", Set.of("CALENDAR_MONTH"),
                        true, true, Set.of("recommendation.agent-use"))));
    }

    @Test
    void acceptsACampusLimitAndRejectsOneWithQuotaMetadata() {
        FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("campus.zone.capacity", "campus",
                        FeatureDefinition.ValueType.LIMIT, null, Set.of(), true, true, Set.of("campus.zone-join"))));
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("campus.zone.capacity", "campus",
                        FeatureDefinition.ValueType.LIMIT, "REQUEST", Set.of("CALENDAR_MONTH"), true, true,
                        Set.of("campus.zone-join")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot define quota metadata");
    }

    @Test
    void acceptsCreditQuotaAndRejectsUnknownUnit() {
        FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("recommendation.agent.requests", "recommendation",
                        FeatureDefinition.ValueType.QUOTA, "CREDIT", Set.of("CALENDAR_MONTH"),
                        true, true, Set.of("recommendation.agent-use"))));
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("recommendation.agent.requests", "recommendation",
                        FeatureDefinition.ValueType.QUOTA, "TOKEN", Set.of("CALENDAR_MONTH"),
                        true, true, Set.of("recommendation.agent-use")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown quota unit");
    }

    @Test
    void rejectsSaleableFeatureWithoutOperationBinding() {
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("learning.offline-download", "learning",
                        FeatureDefinition.ValueType.BOOLEAN, null, Set.of(), false, true, Set.of()))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("saleable feature");
    }

    @Test
    void acceptsADailyQuotaAndRejectsAnUnknownResetPolicy() {
        FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("campus.club.quiz", "campus",
                        FeatureDefinition.ValueType.QUOTA, "REQUEST", Set.of("CALENDAR_DAY"),
                        true, true, Set.of("campus.club-quiz-start"))));
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("campus.club.quiz", "campus",
                        FeatureDefinition.ValueType.QUOTA, "REQUEST", Set.of("CALENDAR_WEEK"),
                        true, true, Set.of("campus.club-quiz-start")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown reset policy");
    }

    @Test
    void rejectsQuotaWithoutResetPolicyAndOwnerMismatch() {
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("recommendation.agent.requests", "recommendation",
                        FeatureDefinition.ValueType.QUOTA, "REQUEST", Set.of(), true, false,
                        Set.of("learning.lesson-content-read")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void acceptsACompositionThatFitsTheValueTypeAndRejectsOneThatDoesNot() {
        FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("assistant.credits", "assistant", FeatureDefinition.ValueType.QUOTA, "CREDIT",
                        Set.of("CALENDAR_MONTH"), true, true, Set.of("assistant.agent-chat"), "SUM"),
                new FeatureDefinition("learning.subscription-catalog.access", "learning", FeatureDefinition.ValueType.BOOLEAN,
                        null, Set.of(), true, true, Set.of("learning.lesson-content-read"), "ANY_TRUE")));
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("assistant.credits", "assistant", FeatureDefinition.ValueType.QUOTA, "CREDIT",
                        Set.of("CALENDAR_MONTH"), true, true, Set.of("assistant.agent-chat"), "ANY_TRUE"))))
                .hasMessageContaining("does not fit");
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("learning.subscription-catalog.access", "learning", FeatureDefinition.ValueType.BOOLEAN,
                        null, Set.of(), true, true, Set.of("learning.lesson-content-read"), "SUM"))))
                .hasMessageContaining("does not fit");
        assertThatThrownBy(() -> FeatureRegistryValidator.validate(List.of(
                new FeatureDefinition("assistant.credits", "assistant", FeatureDefinition.ValueType.QUOTA, "CREDIT",
                        Set.of("CALENDAR_MONTH"), true, true, Set.of("assistant.agent-chat"), "AVERAGE"))))
                .hasMessageContaining("unknown composition");
    }
}
