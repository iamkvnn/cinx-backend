package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ErrorCodedException;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.domain.LabSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LabMinuteQuotaTest {
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final LabEnvironmentFakes.MinuteLedger ledger = new LabEnvironmentFakes.MinuteLedger();
    private final LabMinuteQuota quota = new LabMinuteQuota(ledger, features, new LabEnvironmentCatalog(),
            new LabEnvironmentFakes.MutableClock(Instant.parse("2026-11-15T08:00:00Z")));

    private void plan(Long minutes) {
        when(features.allowance(eq("u1"), eq(LabMinuteQuota.MINUTES), any())).thenReturn(minutes == null ? Optional.empty() : Optional.of(minutes));
    }

    @Test
    void aSessionHoldsItsLengthAndIsChargedWhatItUsedRoundedUp() {
        plan(120L);

        assertThat(quota.tryHold("u1", "s1", 60)).hasValue(60);
        assertThat(quota.left("u1")).isEqualTo(60);
        assertThat(quota.settle("s1", 25 * 60 + 1, 60)).isEqualTo(26);

        assertThat(ledger.holds).containsEntry("s1", "SETTLED");
        assertThat(quota.left("u1")).isEqualTo(94);
    }

    @Test
    void theChargeIsAtLeastOneMinuteAndAtMostTheHold() {
        plan(120L);
        quota.tryHold("u1", "s1", 30);
        quota.tryHold("u1", "s2", 30);

        assertThat(quota.settle("s1", 0, 30)).isEqualTo(1);
        assertThat(quota.settle("s2", 3 * 3600, 30)).isEqualTo(30);
    }

    @Test
    void aFailedSessionGivesItsHoldBack() {
        plan(120L);
        quota.tryHold("u1", "s1", 60);

        quota.release("s1");
        quota.release("s1");

        assertThat(ledger.holds).containsEntry("s1", "RELEASED");
        assertThat(quota.left("u1")).isEqualTo(120);
    }

    @Test
    void theHoldIsShortenedToWhatIsLeft() {
        plan(120L);
        ledger.used = 95;

        assertThat(quota.tryHold("u1", "s1", 60)).hasValue(25);
        assertThat(quota.left("u1")).isZero();
    }

    @Test
    void underFiveMinutesLeftRefusesAndHoldsNothing() {
        plan(120L);
        ledger.used = 116;

        assertThat(quota.tryHold("u1", "s1", 60)).isEqualTo(OptionalInt.empty());
        assertThat(ledger.holds).isEmpty();
        assertThatThrownBy(() -> quota.ensureCanStart("u1")).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((ErrorCodedException) e).getErrorCode()).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
        ledger.used = 115;
        quota.ensureCanStart("u1");
    }

    @Test
    void noAllowanceIsNotEntitledAndAHoldNeverThrows() {
        plan(null);

        assertThatThrownBy(() -> quota.ensureCanStart("u1")).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((ErrorCodedException) e).getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(quota.tryHold("u1", "s1", 60)).isEmpty();
        assertThat(quota.left("u1")).isZero();
    }

    @Test
    void anUnlimitedPlanHoldsTheFullLengthAndHasNoCount() {
        plan(Long.MAX_VALUE);

        assertThat(quota.tryHold("u1", "s1", 90)).hasValue(90);
        assertThat(quota.left("u1")).isNull();
        quota.ensureCanStart("u1");
    }

    private void testPlan(Long minutes) {
        when(features.allowance(eq("u1"), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(minutes == null ? Optional.empty() : Optional.of(minutes));
    }

    @Test
    void aTestMachineIsMeteredByItsOwnFeatureAndPeriodApartFromLearnerMinutes() {
        plan(120L);
        testPlan(1200L);

        assertThat(quota.tryHold("u1", "learn", LabSession.Purpose.LEARN, 60)).hasValue(60);
        assertThat(quota.tryHold("u1", "author", LabSession.Purpose.AUTHOR, 90)).hasValue(90);

        assertThat(ledger.periods).containsEntry("learn", "CM:2026-11").containsEntry("author", "TM:2026-11");
        assertThat(quota.left("u1", LabSession.Purpose.AUTHOR)).isEqualTo(1200 - 150);
        assertThat(quota.settle("author", 20 * 60, 90)).isEqualTo(20);
        assertThat(ledger.holds).containsEntry("author", "SETTLED");
    }

    @Test
    void aTestMachineIsHeldToTheTestMinutesNotTheLearnerOnes() {
        plan(1200L);
        testPlan(null);

        assertThatThrownBy(() -> quota.ensureCanStart("u1", LabSession.Purpose.AUTHOR)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((ErrorCodedException) e).getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(quota.tryHold("u1", "author", LabSession.Purpose.AUTHOR, 60)).isEmpty();
        assertThat(quota.left("u1", LabSession.Purpose.AUTHOR)).isZero();
        quota.ensureCanStart("u1");
    }

    @Test
    void aTestMachineIsRefusedUnderFiveTestMinutesLeftAndShortenedToWhatIsLeft() {
        testPlan(120L);
        ledger.used = 118;

        assertThatThrownBy(() -> quota.ensureCanStart("u1", LabSession.Purpose.AUTHOR)).isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((ErrorCodedException) e).getErrorCode()).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
        assertThat(quota.tryHold("u1", "author", LabSession.Purpose.AUTHOR, 60)).isEmpty();
        ledger.used = 100;
        quota.ensureCanStart("u1", LabSession.Purpose.AUTHOR);
        assertThat(quota.tryHold("u1", "author", LabSession.Purpose.AUTHOR, 60)).hasValue(20);
    }

    @Test
    void anUnlimitedTestPlanHasNoCount() {
        testPlan(Long.MAX_VALUE);

        assertThat(quota.left("u1", LabSession.Purpose.AUTHOR)).isNull();
        assertThat(quota.tryHold("u1", "author", LabSession.Purpose.AUTHOR, 90)).hasValue(90);
        quota.ensureCanStart("u1", LabSession.Purpose.AUTHOR);
    }
}
