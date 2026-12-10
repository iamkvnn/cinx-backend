package com.cinx.learning.catalog.infrastructure.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SubtitleMinuteLedgerAdapterTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 13, 9, 0);
    private static final String PERIOD = "CM:2026-10";

    @Mock
    private SubtitleMinuteUsageJpaRepository usageRepository;
    @Mock
    private SubtitleMinuteHoldJpaRepository holdRepository;
    @InjectMocks
    private SubtitleMinuteLedgerAdapter ledger;

    private SubtitleMinuteUsageJpaEntity usage(long used, long reserved) {
        SubtitleMinuteUsageJpaEntity usage = SubtitleMinuteUsageJpaEntity.builder()
                .userId("owner-1").periodKey(PERIOD).usedMinutes(used).reservedMinutes(reserved).updatedAt(NOW).build();
        doReturn(Optional.of(usage)).when(usageRepository).lock("owner-1", PERIOD);
        return usage;
    }

    private SubtitleMinuteHoldJpaEntity hold(long minutes, String status) {
        SubtitleMinuteHoldJpaEntity hold = SubtitleMinuteHoldJpaEntity.builder().jobId("job-1").userId("owner-1")
                .periodKey(PERIOD).minutes(minutes).status(status).createdAt(NOW).build();
        doReturn(Optional.of(hold)).when(holdRepository).lock("job-1");
        return hold;
    }

    @Test
    void aHoldThatFillsThePoolExactlyIsTaken() {
        SubtitleMinuteUsageJpaEntity usage = usage(40, 5);

        // 40 used + 5 held + 5 asked = 50, not past the 50 allowed
        assertThat(ledger.reserve("owner-1", PERIOD, "job-1", 5, 50, NOW)).isTrue();
        assertThat(usage.getReservedMinutes()).isEqualTo(10);
        verify(holdRepository).save(any());
    }

    @Test
    void aHoldOneMinutePastThePoolIsRefused() {
        SubtitleMinuteUsageJpaEntity usage = usage(40, 5);

        // 40 + 5 + 6 = 51, one past the 50 allowed
        assertThat(ledger.reserve("owner-1", PERIOD, "job-1", 6, 50, NOW)).isFalse();
        assertThat(usage.getReservedMinutes()).isEqualTo(5);
        verify(holdRepository, never()).save(any());
    }

    @Test
    void theSameJobIsHeldOnce() {
        doReturn(true).when(holdRepository).existsById("job-1");

        assertThat(ledger.reserve("owner-1", PERIOD, "job-1", 5, 50, NOW)).isTrue();
        verify(usageRepository, never()).lock(any(), any());
        verify(holdRepository, never()).save(any());
    }

    @Test
    void anUnlimitedPlanTakesAnyHold() {
        usage(10_000, 0);

        assertThat(ledger.reserve("owner-1", PERIOD, "job-1", 9_999, Long.MAX_VALUE, NOW)).isTrue();
    }

    @Test
    void settlingChargesTheMeasuredMinutesAndFreesTheHold() {
        SubtitleMinuteUsageJpaEntity usage = usage(20, 15);
        SubtitleMinuteHoldJpaEntity hold = hold(15, "RESERVED");

        ledger.settle("job-1", 12L, NOW);

        // used 20 + 12 = 32; held 15 - 15 = 0
        assertThat(usage.getUsedMinutes()).isEqualTo(32);
        assertThat(usage.getReservedMinutes()).isZero();
        assertThat(hold.getStatus()).isEqualTo("SETTLED");
        assertThat(hold.getChargedMinutes()).isEqualTo(12);
    }

    @Test
    void settlingWithoutAMeasureChargesWhatWasHeld() {
        SubtitleMinuteUsageJpaEntity usage = usage(20, 15);
        hold(15, "RESERVED");

        ledger.settle("job-1", null, NOW);

        // used 20 + 15 held = 35
        assertThat(usage.getUsedMinutes()).isEqualTo(35);
        assertThat(usage.getReservedMinutes()).isZero();
    }

    @Test
    void releasingChargesNothing() {
        SubtitleMinuteUsageJpaEntity usage = usage(20, 15);
        SubtitleMinuteHoldJpaEntity hold = hold(15, "RESERVED");

        ledger.release("job-1", NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(20);
        assertThat(usage.getReservedMinutes()).isZero();
        assertThat(hold.getStatus()).isEqualTo("RELEASED");
    }

    @Test
    void aClosedHoldIsNotChargedTwice() {
        hold(15, "SETTLED");

        ledger.settle("job-1", 12L, NOW);

        verify(usageRepository, never()).lock(any(), any());
    }
}
