package com.cinx.learning.lab.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** BR-LAB-08: a submission scores 10 × the weight of the tests it passed over the weight of every test, two decimals, half up. */
public final class LabScore {
    private LabScore() {
    }

    /** {@code weights} by test id holds every test of the release; a test the result does not mention counts as failed */
    public static BigDecimal of(Map<String, Integer> weights, LabRunResult result) {
        long total = weights.values().stream().mapToLong(Integer::longValue).sum();
        if (total == 0 || result.outcome() != LabRunOutcome.OK) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        long passed = result.cases().stream()
                .filter(c -> c.status() == LabCaseStatus.PASSED && weights.containsKey(c.caseId()))
                .map(LabRunResult.Case::caseId)
                .distinct()
                .mapToLong(id -> weights.get(id))
                .sum();
        return BigDecimal.TEN.multiply(BigDecimal.valueOf(passed)).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
    }

    /**
     * A PROJECT scores 10 × the tests of the release's list that the result reports PASSED over the list's size, one
     * point a test. A test the result does not report counts as failed, an id outside the list is ignored, and a test
     * reported more than once passes only when every report passed.
     */
    public static BigDecimal ofTests(Collection<String> testIds, LabRunResult result) {
        long total = testIds.stream().distinct().count();
        if (total == 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.TEN.multiply(BigDecimal.valueOf(passedTests(testIds, result)))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
    }

    /** How many tests of the list the result reports PASSED */
    public static long passedTests(Collection<String> testIds, LabRunResult result) {
        Set<String> listed = Set.copyOf(testIds);
        Map<String, List<LabTestStatus>> reported = result.tests().stream().filter(t -> listed.contains(t.testId()))
                .collect(Collectors.groupingBy(LabRunResult.Test::testId, Collectors.mapping(LabRunResult.Test::status, Collectors.toList())));
        return reported.values().stream().filter(statuses -> statuses.stream().allMatch(s -> s == LabTestStatus.PASSED)).count();
    }

    /**
     * An ENVIRONMENT scores 10 × the steps of the release the result reports passed over the release's steps, one point a
     * step. A step the result does not report counts as failed and an id outside the list is ignored.
     */
    public static BigDecimal ofSteps(Collection<String> stepIds, LabRunResult result) {
        long total = stepIds.stream().distinct().count();
        if (total == 0 || result.outcome() != LabRunOutcome.OK) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.TEN.multiply(BigDecimal.valueOf(passedSteps(stepIds, result)))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
    }

    /** How many steps of the list the result reports passed; a step reported twice passes only when both reports did */
    public static long passedSteps(Collection<String> stepIds, LabRunResult result) {
        Set<String> listed = Set.copyOf(stepIds);
        Map<String, List<Boolean>> reported = result.steps().stream().filter(s -> listed.contains(s.stepId()))
                .collect(Collectors.groupingBy(LabRunResult.Step::stepId, Collectors.mapping(LabRunResult.Step::passed, Collectors.toList())));
        return reported.values().stream().filter(passed -> passed.stream().allMatch(Boolean::booleanValue)).count();
    }

    public static boolean passes(BigDecimal score, BigDecimal passScore) {
        return score.compareTo(passScore) >= 0;
    }
}
