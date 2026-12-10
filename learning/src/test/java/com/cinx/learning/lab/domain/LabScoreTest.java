package com.cinx.learning.lab.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LabScoreTest {
    private static final Map<String, Integer> WEIGHTS = new LinkedHashMap<>(Map.of("a", 1, "b", 1, "c", 1));

    private static LabRunResult ran(LabRunOutcome outcome, String... passed) {
        List<LabRunResult.Case> cases = List.of("a", "b", "c").stream()
                .map(id -> new LabRunResult.Case(id, List.of(passed).contains(id) ? LabCaseStatus.PASSED : LabCaseStatus.WRONG_ANSWER, 1, 1, null, null))
                .toList();
        return new LabRunResult(outcome, null, null, cases, Instant.now(), Instant.now());
    }

    @Test
    void scoresTheWeightPassedOutOfTenRoundedHalfUp() {
        assertThat(LabScore.of(WEIGHTS, ran(LabRunOutcome.OK, "a", "b", "c"))).isEqualByComparingTo("10.00");
        assertThat(LabScore.of(WEIGHTS, ran(LabRunOutcome.OK, "a"))).isEqualTo(new BigDecimal("3.33"));
        assertThat(LabScore.of(WEIGHTS, ran(LabRunOutcome.OK, "a", "b"))).isEqualTo(new BigDecimal("6.67"));
        assertThat(LabScore.of(Map.of("a", 1, "b", 7), ran(LabRunOutcome.OK, "b"))).isEqualTo(new BigDecimal("8.75"));
    }

    @Test
    void codeThatNeverRanScoresZeroAndAnUnknownOrRepeatedTestCountsNothing() {
        assertThat(LabScore.of(WEIGHTS, ran(LabRunOutcome.COMPILE_ERROR, "a"))).isEqualTo(new BigDecimal("0.00"));
        LabRunResult padded = new LabRunResult(LabRunOutcome.OK, null, null, List.of(
                new LabRunResult.Case("a", LabCaseStatus.PASSED, 1, 1, null, null),
                new LabRunResult.Case("a", LabCaseStatus.PASSED, 1, 1, null, null),
                new LabRunResult.Case("zzz", LabCaseStatus.PASSED, 1, 1, null, null)), Instant.now(), Instant.now());
        assertThat(LabScore.of(WEIGHTS, padded)).isEqualTo(new BigDecimal("3.33"));
    }

    @Test
    void thePassScoreIsInclusive() {
        assertThat(LabScore.passes(new BigDecimal("5.00"), new BigDecimal("5"))).isTrue();
        assertThat(LabScore.passes(new BigDecimal("4.99"), new BigDecimal("5"))).isFalse();
    }
}
