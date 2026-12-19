package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EntitlementSnapshotBuilderTest {
    static final Instant NOW = Instant.parse("2026-10-07T03:00:00Z");

    @Mock PlanCatalogLookup plans;
    @Mock CurrentSubscriptionPointerRepository pointers;
    @Mock CommerceSubscriptionRepository subscriptions;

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

    // ---- two plans

    @Test
    @SuppressWarnings("unchecked")
    void twoPlansAreMergedByEachFeaturesRuleAndTheVersionIsTheSumOfBoth() {
        givenTwoPlans("ACTIVE");
        when(plans.compositionOf(any())).thenReturn(Map.of("assistant.credits", "SUM"));

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(both(), "user-1", plans, NOW);

        assertThat(snapshot.get("entitlementVersion")).isEqualTo(7L);
        assertThat(snapshot.get("accessStatus")).isEqualTo("ACTIVE");
        List<Map<String, Object>> features = (List<Map<String, Object>>) snapshot.get("features");
        assertThat(features).extracting(f -> f.get("key")).containsExactly(
                "assistant.course-checks", "assistant.credits", "learning.lab.runs", "learning.subscription-catalog.access");
        assertThat(feature(features, "assistant.credits")).containsEntry("limit", 5000L).containsEntry("enabled", true);
        assertThat(feature(features, "learning.lab.runs")).containsEntry("limit", 300L);
        assertThat(feature(features, "learning.subscription-catalog.access")).containsEntry("enabled", true);
        assertThat((List<Map<String, Object>>) snapshot.get("sources")).extracting(s -> s.get("subscriptionSlot"))
                .containsExactly("BASE", "CREATOR");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aQuotaWithoutARuleTakesTheLargerOfTheTwo() {
        givenTwoPlans("ACTIVE");
        when(plans.compositionOf(any())).thenReturn(Map.of());

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(both(), "user-1", plans, NOW);

        assertThat(feature((List<Map<String, Object>>) snapshot.get("features"), "assistant.credits")).containsEntry("limit", 3000L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPlanThatIsNotInForceAddsNoFeaturesButStaysInTheSources() {
        givenTwoPlans("ENDED");
        lenient().when(plans.compositionOf(any())).thenReturn(Map.of("assistant.credits", "SUM"));

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(both(), "user-1", plans, NOW);

        List<Map<String, Object>> features = (List<Map<String, Object>>) snapshot.get("features");
        assertThat(features).extracting(f -> f.get("key")).doesNotContain("assistant.course-checks");
        assertThat(feature(features, "assistant.credits")).containsEntry("limit", 2000L);
        assertThat(snapshot.get("accessStatus")).isEqualTo("ACTIVE");
        assertThat((List<?>) snapshot.get("sources")).hasSize(2);
    }

    @Test
    void theSnapshotCarriesTheEarliestEndAsTheReconcileTimeAndTheLatestAsTheAccessEnd() {
        givenTwoPlans("ACTIVE");
        when(plans.compositionOf(any())).thenReturn(Map.of());
        List<EntitlementSnapshotBuilder.Current> current = both();
        current.get(1).subscription().setCurrentPeriodEnd(LocalDateTime.of(2026, 12, 1, 0, 0));

        Map<String, Object> snapshot = EntitlementSnapshotBuilder.build(current, "user-1", plans, NOW);

        assertThat(snapshot.get("reconcileBy")).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(snapshot.get("accessEffectiveUntil")).isEqualTo(Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    void theCurrentSubscriptionsAreTheOnesBothPointersName() {
        CommerceSubscription base = subscription();
        CommerceSubscription creator = subscription();
        creator.setId("sub-c");
        when(pointers.find("s1", "BASE")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder()
                .subjectId("s1").subscriptionSlotCode("BASE").subscriptionId("sub-1").build()));
        when(pointers.find("s1", "CREATOR")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder()
                .subjectId("s1").subscriptionSlotCode("CREATOR").subscriptionId("sub-c").build()));
        when(subscriptions.findById("sub-c")).thenReturn(Optional.of(creator));

        List<EntitlementSnapshotBuilder.Current> current = EntitlementSnapshotBuilder.currentOf(base, pointers, subscriptions);

        assertThat(current).extracting(EntitlementSnapshotBuilder.Current::slot).containsExactly("BASE", "CREATOR");
        assertThat(current.get(0).subscription()).isSameAs(base);
    }

    @Test
    void aSubscriptionNoPointerNamesYetIsStillPublishedInTheBaseSlot() {
        List<EntitlementSnapshotBuilder.Current> current = EntitlementSnapshotBuilder.currentOf(subscription(), pointers, subscriptions);

        assertThat(current).singleElement().satisfies(value -> assertThat(value.slot()).isEqualTo("BASE"));
    }

    private void givenTwoPlans(String creatorAccess) {
        when(plans.versionById("pv-learner")).thenReturn(Optional.of(new PlanVersionRef("pv-learner", "p1", "LEARNER_PLUS", 2)));
        when(plans.versionById("pv-creator")).thenReturn(Optional.of(new PlanVersionRef("pv-creator", "p2", "INSTRUCTOR_PRO", 1)));
        when(plans.grantsOf("pv-learner")).thenReturn(List.of(
                new PlanFeatureGrant("assistant.credits", "QUOTA", null, 2000L, false, "CREDIT", "CALENDAR_MONTH"),
                new PlanFeatureGrant("learning.lab.runs", "QUOTA", null, 300L, false, "REQUEST", "CALENDAR_MONTH"),
                new PlanFeatureGrant("learning.subscription-catalog.access", "BOOLEAN", true, null, null, null, null)));
        lenient().when(plans.grantsOf("pv-creator")).thenReturn(List.of(
                new PlanFeatureGrant("assistant.credits", "QUOTA", null, 3000L, false, "CREDIT", "CALENDAR_MONTH"),
                new PlanFeatureGrant("assistant.course-checks", "QUOTA", null, 5L, false, "REQUEST", "CALENDAR_MONTH"),
                new PlanFeatureGrant("learning.subscription-catalog.access", "BOOLEAN", false, null, null, null, null)));
        creatorAccess(creatorAccess);
    }

    private String creatorAccessStatus = "ACTIVE";

    private void creatorAccess(String value) {
        creatorAccessStatus = value;
    }

    private List<EntitlementSnapshotBuilder.Current> both() {
        CommerceSubscription base = CommerceSubscription.builder().id("sub-1").subjectId("s1").planVersionId("pv-learner")
                .billingStatus("ACTIVE").accessStatus("ACTIVE").aggregateVersion(4)
                .currentPeriodStart(LocalDateTime.of(2026, 10, 1, 0, 0)).currentPeriodEnd(LocalDateTime.of(2026, 11, 1, 0, 0)).build();
        CommerceSubscription creator = CommerceSubscription.builder().id("sub-c").subjectId("s1").planVersionId("pv-creator")
                .billingStatus("ACTIVE").accessStatus(creatorAccessStatus).aggregateVersion(3)
                .currentPeriodStart(LocalDateTime.of(2026, 10, 15, 0, 0)).currentPeriodEnd(LocalDateTime.of(2026, 11, 15, 0, 0)).build();
        return List.of(new EntitlementSnapshotBuilder.Current("BASE", base), new EntitlementSnapshotBuilder.Current("CREATOR", creator));
    }

    private static Map<String, Object> feature(List<Map<String, Object>> features, String key) {
        return features.stream().filter(f -> key.equals(f.get("key"))).findFirst().orElseThrow();
    }

    private static CommerceSubscription subscription() {
        return CommerceSubscription.builder().id("sub-1").subjectId("s1").planVersionId("pv7").billingStatus("ACTIVE")
                .accessStatus("ACTIVE").aggregateVersion(4).currentPeriodStart(LocalDateTime.of(2026, 10, 1, 0, 0))
                .currentPeriodEnd(LocalDateTime.of(2026, 11, 1, 0, 0)).build();
    }
}
