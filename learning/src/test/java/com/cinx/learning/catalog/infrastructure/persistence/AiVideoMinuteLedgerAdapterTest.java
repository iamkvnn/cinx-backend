package com.cinx.learning.catalog.infrastructure.persistence;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiVideoMinuteLedgerAdapterTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 24, 9, 0);

    private AiVideoMinuteUsageJpaRepository usages;
    private AiVideoMinuteHoldJpaRepository holds;
    private AiVideoMinuteLedgerAdapter ledger;
    private AiVideoMinuteUsageJpaEntity usage;
    private AiVideoMinuteHoldJpaEntity hold;

    @BeforeEach
    void setUp() {
        usages = mock(AiVideoMinuteUsageJpaRepository.class);
        holds = mock(AiVideoMinuteHoldJpaRepository.class);
        ledger = new AiVideoMinuteLedgerAdapter(usages, holds);
        usage = AiVideoMinuteUsageJpaEntity.builder().userId("u1").periodKey("CM:2026-11").usedMinutes(10).reservedMinutes(4).updatedAt(NOW).build();
        hold = AiVideoMinuteHoldJpaEntity.builder().buildId("b1").userId("u1").periodKey("CM:2026-11").minutes(4).status("RESERVED").createdAt(NOW).build();
        when(usages.lock("u1", "CM:2026-11")).thenReturn(Optional.of(usage));
        when(holds.lock("b1")).thenReturn(Optional.of(hold));
    }

    @Test
    void reserveHoldsMinutesWhileUsedPlusHeldStaysWithinTheLimit() {
        when(holds.existsById("b2")).thenReturn(false);

        assertThat(ledger.reserve("u1", "CM:2026-11", "b2", 6, 20, NOW)).isTrue();
        assertThat(usage.getReservedMinutes()).isEqualTo(10);
        verify(holds).save(any(AiVideoMinuteHoldJpaEntity.class));
    }

    @Test
    void reserveRefusesWhatWouldGoOverTheLimitAndHoldsNothing() {
        when(holds.existsById("b2")).thenReturn(false);

        assertThat(ledger.reserve("u1", "CM:2026-11", "b2", 7, 20, NOW)).isFalse();
        assertThat(usage.getReservedMinutes()).isEqualTo(4);
        verify(holds, never()).save(any());
    }

    @Test
    void settleChargesWhatWasUsedAndFreesTheRestOfTheHold() {
        ledger.settle("b1", 3L, NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(13);
        assertThat(usage.getReservedMinutes()).isZero();
        assertThat(hold.getStatus()).isEqualTo("SETTLED");
        assertThat(hold.getChargedMinutes()).isEqualTo(3);
    }

    @Test
    void settleNeverChargesAboveTheHold() {
        ledger.settle("b1", 99L, NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(14);
        assertThat(hold.getChargedMinutes()).isEqualTo(4);
    }

    @Test
    void settleWithNoFigureChargesTheWholeHold() {
        ledger.settle("b1", null, NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(14);
    }

    @Test
    void releaseChargesNothing() {
        ledger.release("b1", NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(10);
        assertThat(usage.getReservedMinutes()).isZero();
        assertThat(hold.getStatus()).isEqualTo("RELEASED");
    }

    @Test
    void aClosedHoldIsLeftAlone() {
        hold.setStatus("RELEASED");

        ledger.settle("b1", 3L, NOW);
        ledger.release("b1", NOW);

        assertThat(usage.getUsedMinutes()).isEqualTo(10);
        assertThat(usage.getReservedMinutes()).isEqualTo(4);
    }
}
