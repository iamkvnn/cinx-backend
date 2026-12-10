package com.cinx.learning.lab.application;

import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LabRunQuotaTest {
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final LabFakes.Ledger ledger = new LabFakes.Ledger();
    private final LabRunQuota quota = new LabRunQuota(ledger, features, Clock.fixed(Instant.parse("2026-11-15T08:00:00Z"), ZoneOffset.UTC));

    @Test
    void aHeldRunIsChargedWhenGradedAndGivenBackWhenTheRunnerFails() {
        when(features.allowance(eq("u1"), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(300L));

        quota.hold("u1", "a1");
        quota.hold("u1", "a2");
        quota.settle("a1");
        quota.release("a2");
        quota.release("a1");

        assertThat(ledger.holds).containsEntry("a1", "SETTLED").containsEntry("a2", "RELEASED");
        assertThat(quota.left("u1")).isEqualTo(299);
    }

    @Test
    void anUnlimitedPlanHasNoCountAndNoPlanHasNone() {
        when(features.allowance(eq("max"), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(Long.MAX_VALUE));
        when(features.allowance(eq("none"), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.empty());

        assertThat(quota.left("max")).isNull();
        assertThat(quota.left("none")).isZero();
    }
}
