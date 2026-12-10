package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EntitlementSnapshotBuilderTest {
    static final Instant NOW = Instant.parse("2026-10-07T03:00:00Z");

    @Mock PlanCatalogLookup plans;

    @Test
    void theSourceNamesThePlansCodeAndRealVersionNotThePlanVersionId() {
        when(plans.versionById("pv7")).thenReturn(Optional.of(new PlanVersionRef("pv7", "plan-1", "LEARNER_PLUS", 3)));
        when(plans.grantsOf("pv7")).thenReturn(List.of());

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(subscription(), "user-1", plans, NOW);

        Map<?, ?> source = (Map<?, ?>) ((List<?>) snapshot.get("sources")).get(0);
        assertThat(source.get("planCode")).isEqualTo("LEARNER_PLUS");
        assertThat(source.get("planVersion")).isEqualTo(3L);
        assertThat(source.get("productLine")).isEqualTo("DEFAULT_USER_BASE");
        assertThat(snapshot.get("userId")).isEqualTo("user-1");
        assertThat(snapshot.get("accessEffectiveUntil")).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
    }

    @Test
    void anUnknownPlanVersionFallsBackToItsIdAndVersionOne() {
        when(plans.versionById("pv7")).thenReturn(Optional.empty());
        when(plans.grantsOf("pv7")).thenReturn(List.of());

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(subscription(), "user-1", plans, NOW);

        Map<?, ?> source = (Map<?, ?>) ((List<?>) snapshot.get("sources")).get(0);
        assertThat(source.get("planCode")).isEqualTo("pv7");
        assertThat(source.get("planVersion")).isEqualTo(1L);
    }

    private static CommerceSubscription subscription() {
        return CommerceSubscription.builder().id("sub-1").subjectId("s1").planVersionId("pv7").billingStatus("ACTIVE")
                .accessStatus("ACTIVE").aggregateVersion(4).currentPeriodStart(LocalDateTime.of(2026, 10, 1, 0, 0))
                .currentPeriodEnd(LocalDateTime.of(2026, 11, 1, 0, 0)).build();
    }
}
