package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EntitlementCatalogRepublisherTest {
    private static final PlanFeatureGrant ASSISTANT = new PlanFeatureGrant("assistant.credits", "QUOTA", null, 300L, false, "CREDIT", "CALENDAR_MONTH");
    private static final PlanFeatureGrant LAB = new PlanFeatureGrant("learning.lab.runs", "QUOTA", null, 300L, false, "REQUEST", "CALENDAR_MONTH");

    private final PlanCatalogLookup plans = mock(PlanCatalogLookup.class);
    private final CommerceSubscriptionRepository subscriptions = mock(CommerceSubscriptionRepository.class);
    private final SubscriptionProvisioningService provisioning = mock(SubscriptionProvisioningService.class);
    private final Map<String, String> stored = new HashMap<>();
    private final EntitlementFingerprints fingerprints = new EntitlementFingerprints() {
        public Optional<String> find(String planVersionId) {
            return Optional.ofNullable(stored.get(planVersionId));
        }

        public void save(String planVersionId, String fingerprint, LocalDateTime republishedAt) {
            stored.put(planVersionId, fingerprint);
        }
    };
    private EntitlementCatalogRepublisher republisher;

    @BeforeEach
    void setUp() {
        republisher = new EntitlementCatalogRepublisher(plans, subscriptions, provisioning, fingerprints,
                Clock.fixed(Instant.parse("2026-11-15T08:00:00Z"), ZoneOffset.UTC));
        when(subscriptions.findCurrentPlanVersionIds()).thenReturn(List.of("free-v1"));
        when(provisioning.republish("free-v1")).thenReturn(260);
    }

    @Test
    void aPlanVersionWhoseGrantsChangedIsRepublishedOnce() {
        when(plans.grantsOf("free-v1")).thenReturn(List.of(ASSISTANT));
        stored.put("free-v1", EntitlementCatalogRepublisher.fingerprint(List.of(ASSISTANT)));
        assertThat(republisher.republishChanged()).isZero();
        verify(provisioning, never()).republish("free-v1");

        // a migration grants a new feature on the version
        when(plans.grantsOf("free-v1")).thenReturn(List.of(LAB, ASSISTANT));
        assertThat(republisher.republishChanged()).isEqualTo(260);
        assertThat(republisher.republishChanged()).isZero();
        verify(provisioning).republish("free-v1");
    }

    @Test
    void aVersionNeverPublishedThroughThisIsRepublishedTheFirstTime() {
        when(plans.grantsOf("free-v1")).thenReturn(List.of(ASSISTANT, LAB));

        assertThat(republisher.republishChanged()).isEqualTo(260);
        assertThat(stored).containsKey("free-v1");
    }

    @Test
    void theFingerprintIgnoresTheOrderOfGrantsButNotTheirNumbers() {
        assertThat(EntitlementCatalogRepublisher.fingerprint(List.of(LAB, ASSISTANT)))
                .isEqualTo(EntitlementCatalogRepublisher.fingerprint(List.of(ASSISTANT, LAB)));
        PlanFeatureGrant more = new PlanFeatureGrant("learning.lab.runs", "QUOTA", null, 3000L, false, "REQUEST", "CALENDAR_MONTH");
        assertThat(EntitlementCatalogRepublisher.fingerprint(List.of(more, ASSISTANT)))
                .isNotEqualTo(EntitlementCatalogRepublisher.fingerprint(List.of(LAB, ASSISTANT)));
    }
}
