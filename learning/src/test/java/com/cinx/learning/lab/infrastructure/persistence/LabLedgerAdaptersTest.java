package com.cinx.learning.lab.infrastructure.persistence;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LabLedgerAdaptersTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 9, 0);

    private final LabRunUsageJpaRepository runUsage = mock(LabRunUsageJpaRepository.class);
    private final LabRunHoldJpaRepository runHolds = mock(LabRunHoldJpaRepository.class);
    private final LabRunLedgerAdapter runs = new LabRunLedgerAdapter(runUsage, runHolds);

    private final LabMinuteUsageJpaRepository minuteUsage = mock(LabMinuteUsageJpaRepository.class);
    private final LabMinuteHoldJpaRepository minuteHolds = mock(LabMinuteHoldJpaRepository.class);
    private final LabMinuteLedgerAdapter minutes = new LabMinuteLedgerAdapter(minuteUsage, minuteHolds);

    @Test
    void aRunIsReservedOnceAndOnlyWithinTheLimit() {
        LabRunUsageJpaEntity usage = LabRunUsageJpaEntity.builder().usedRuns(4).build();
        when(runUsage.lock("u", "p")).thenReturn(Optional.of(usage));

        assertThat(runs.reserve("u", "p", "a1", 4, NOW)).isFalse();
        verify(runHolds, never()).save(any());

        assertThat(runs.reserve("u", "p", "a1", Long.MAX_VALUE, NOW)).isTrue();
        assertThat(usage.getReservedRuns()).isEqualTo(1);
        ArgumentCaptor<LabRunHoldJpaEntity> hold = ArgumentCaptor.forClass(LabRunHoldJpaEntity.class);
        verify(runHolds).save(hold.capture());
        assertThat(hold.getValue().getStatus()).isEqualTo("RESERVED");

        when(runHolds.existsById("a1")).thenReturn(true);
        assertThat(runs.reserve("u", "p", "a1", 0, NOW)).isTrue();
        assertThat(usage.getReservedRuns()).isEqualTo(1);
    }

    @Test
    void aFirstRunOpensTheUsageRow() {
        when(runUsage.lock("u", "p")).thenReturn(Optional.empty());
        when(runUsage.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(runs.reserve("u", "p", "a1", 5, NOW)).isTrue();

        verify(runUsage).saveAndFlush(any());
        verify(runHolds).save(any());
    }

    @Test
    void settlingChargesARunAndReleasingGivesItBackOnce() {
        LabRunUsageJpaEntity usage = LabRunUsageJpaEntity.builder().reservedRuns(2).build();
        LabRunHoldJpaEntity first = LabRunHoldJpaEntity.builder().userId("u").periodKey("p").runs(1).status("RESERVED").build();
        LabRunHoldJpaEntity second = LabRunHoldJpaEntity.builder().userId("u").periodKey("p").runs(1).status("RESERVED").build();
        when(runUsage.lock("u", "p")).thenReturn(Optional.of(usage));
        when(runHolds.lock("a1")).thenReturn(Optional.of(first));
        when(runHolds.lock("a2")).thenReturn(Optional.of(second));

        runs.settle("a1", NOW);
        runs.release("a2", NOW);
        runs.settle("a1", NOW);

        assertThat(usage.getUsedRuns()).isEqualTo(1);
        assertThat(usage.getReservedRuns()).isZero();
        assertThat(first.getStatus()).isEqualTo("SETTLED");
        assertThat(second.getStatus()).isEqualTo("RELEASED");
    }

    @Test
    void spentRunsIncludeReservedOnes() {
        when(runUsage.findById(new LabRunUsageJpaEntity.Key("u", "p")))
                .thenReturn(Optional.of(LabRunUsageJpaEntity.builder().usedRuns(3).reservedRuns(2).build()));

        assertThat(runs.spent("u", "p")).isEqualTo(5);
        assertThat(runs.spent("u", "other")).isZero();
    }

    @Test
    void minutesAreReservedOnceAndOnlyWithinTheLimit() {
        LabMinuteUsageJpaEntity usage = LabMinuteUsageJpaEntity.builder().usedMinutes(50).build();
        when(minuteUsage.lock("u", "p")).thenReturn(Optional.of(usage));

        assertThat(minutes.reserve("u", "p", "s1", 20, 60, NOW)).isFalse();
        assertThat(minutes.reserve("u", "p", "s1", 10, 60, NOW)).isTrue();
        assertThat(usage.getReservedMinutes()).isEqualTo(10);
        verify(minuteHolds).save(any());

        when(minuteHolds.existsById("s1")).thenReturn(true);
        assertThat(minutes.reserve("u", "p", "s1", 100, 0, NOW)).isTrue();
        assertThat(usage.getReservedMinutes()).isEqualTo(10);
    }

    @Test
    void aFirstSessionOpensTheMinuteUsageRow() {
        when(minuteUsage.lock("u", "p")).thenReturn(Optional.empty());
        when(minuteUsage.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(minutes.reserve("u", "p", "s1", 10, Long.MAX_VALUE, NOW)).isTrue();

        verify(minuteUsage).saveAndFlush(any());
    }

    @Test
    void settlingChargesTheUsedMinutesAndNeverANegativeAmount() {
        LabMinuteUsageJpaEntity usage = LabMinuteUsageJpaEntity.builder().reservedMinutes(30).build();
        LabMinuteHoldJpaEntity first = minuteHold(20);
        LabMinuteHoldJpaEntity second = minuteHold(20);
        when(minuteUsage.lock("u", "p")).thenReturn(Optional.of(usage));
        when(minuteHolds.lock("s1")).thenReturn(Optional.of(first));
        when(minuteHolds.lock("s2")).thenReturn(Optional.of(second));

        minutes.settle("s1", 7, NOW);
        minutes.settle("s2", -5, NOW);
        minutes.release("s1", NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(7);
        assertThat(usage.getReservedMinutes()).isZero();
        assertThat(first.getStatus()).isEqualTo("SETTLED");
        assertThat(first.getChargedMinutes()).isEqualTo(7);
        assertThat(second.getChargedMinutes()).isZero();
    }

    @Test
    void spentMinutesIncludeReservedOnes() {
        when(minuteUsage.findById(new LabMinuteUsageJpaEntity.Key("u", "p")))
                .thenReturn(Optional.of(LabMinuteUsageJpaEntity.builder().usedMinutes(3).reservedMinutes(2).build()));

        assertThat(minutes.spent("u", "p")).isEqualTo(5);
        assertThat(minutes.spent("u", "other")).isZero();
    }

    private static LabMinuteHoldJpaEntity minuteHold(long minutes) {
        return LabMinuteHoldJpaEntity.builder().userId("u").periodKey("p").minutes(minutes).status("RESERVED").build();
    }
}
