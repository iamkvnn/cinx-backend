package com.cinx.learning.lab.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabEnvironmentCheckTest {
    private static final List<String> IDS = List.of("a", "b");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 15, 8, 0);

    private static LabCheck.EnvironmentStep step(String id, Boolean before, Boolean solveOk, Boolean after) {
        return new LabCheck.EnvironmentStep(id, before, "before " + id, solveOk, "solve log " + id, after, "after " + id);
    }

    private static List<LabCheck.Issue> verdict(boolean setupOk, LabCheck.EnvironmentStep... steps) {
        return new LabCheck.Environment(setupOk, "setup log", 10, List.of(steps)).verdict(IDS);
    }

    private static List<String> codes(List<LabCheck.Issue> issues) {
        return issues.stream().map(i -> i.code().name() + (i.caseId() == null ? "" : ":" + i.caseId())).toList();
    }

    @Test
    void itPassesOnlyWhenSetupWorkedEveryCheckFailedBeforeEverySolveWorkedAndEveryCheckPassedAfter() {
        assertThat(verdict(true, step("a", false, true, true), step("b", false, true, true))).isEmpty();
    }

    @Test
    void aFailedSetupIsTheOnlyIssueAndCarriesTheLog() {
        List<LabCheck.Issue> issues = verdict(false, step("a", null, null, null));

        assertThat(codes(issues)).containsExactly("SETUP_FAILED");
        assertThat(issues.get(0).detail()).isEqualTo("setup log");
    }

    @Test
    void aCheckThatPassesOnAFreshMachineIsCheckPassesBeforeForThatStep() {
        List<LabCheck.Issue> issues = verdict(true, step("a", true, true, true), step("b", false, true, true));

        assertThat(codes(issues)).containsExactly("CHECK_PASSES_BEFORE:a");
        assertThat(issues.get(0).detail()).isEqualTo("before a");
    }

    @Test
    void aSolveScriptThatFailsIsSolveFailedWithItsLog() {
        List<LabCheck.Issue> issues = verdict(true, step("a", false, false, true), step("b", false, true, true));

        assertThat(codes(issues)).containsExactly("SOLVE_FAILED:a");
        assertThat(issues.get(0).detail()).isEqualTo("solve log a");
    }

    @Test
    void aCheckThatStillFailsAfterTheSolveScriptsIsCheckFailsAfter() {
        List<LabCheck.Issue> issues = verdict(true, step("a", false, true, true), step("b", false, true, false));

        assertThat(codes(issues)).containsExactly("CHECK_FAILS_AFTER:b");
        assertThat(issues.get(0).detail()).isEqualTo("after b");
    }

    @Test
    void everyBrokenConditionOfEveryStepIsListed() {
        assertThat(codes(verdict(true, step("a", true, false, false), step("b", false, true, false))))
                .containsExactly("CHECK_PASSES_BEFORE:a", "SOLVE_FAILED:a", "CHECK_FAILS_AFTER:a", "CHECK_FAILS_AFTER:b");
    }

    @Test
    void aStepTheRunnerDidNotReportOrNeverRanBeforeIsARunnerError() {
        assertThat(codes(verdict(true, step("a", false, true, true)))).containsExactly("RUNNER_ERROR:b");
        assertThat(codes(verdict(true, step("a", null, null, null), step("b", false, true, true)))).containsExactly("RUNNER_ERROR:a");
    }

    @Test
    void aStepNotInTheDraftIsIgnoredAndNoStepsIsNoSteps() {
        assertThat(verdict(true, step("a", false, true, true), step("b", false, true, true), step("zzz", true, false, false))).isEmpty();
        assertThat(codes(new LabCheck.Environment(true, null, 0, List.of()).verdict(List.of()))).containsExactly("NO_STEPS");
    }

    @Test
    void recordingTheResultSetsTheStatusAndKeepsWhatTheRunnerReported() {
        LabCheck running = LabCheck.queuedEnvironment(NOW).running();
        LabCheck.Environment good = new LabCheck.Environment(true, null, 5, List.of(step("a", false, true, true), step("b", false, true, true)));
        LabCheck.Environment bad = new LabCheck.Environment(true, null, 5, List.of(step("a", false, true, true), step("b", true, true, true)));

        LabCheck passed = running.recordEnvironment(good, IDS, NOW.plusMinutes(1));
        LabCheck failed = running.recordEnvironment(bad, IDS, NOW.plusMinutes(1));

        assertThat(running.status()).isEqualTo(LabCheckStatus.RUNNING);
        assertThat(passed.status()).isEqualTo(LabCheckStatus.PASSED);
        assertThat(passed.environment()).isEqualTo(good);
        assertThat(passed.finishedAt()).isEqualTo(NOW.plusMinutes(1));
        assertThat(passed.startedAt()).isEqualTo(NOW);
        assertThat(failed.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(failed.issues()).extracting(LabCheck.Issue::code).containsExactly(LabCheck.IssueCode.CHECK_PASSES_BEFORE);
    }

    @Test
    void aTasksScoreIsTenTimesThePassedTasksOverTheReleasesTasksAndAMissingTaskFails() {
        List<String> ids = List.of("a", "b", "c");

        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK, ok("a"), ok("b"), ok("c")))).isEqualByComparingTo("10.00");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK, ok("a"), ok("b"), bad("c")))).isEqualByComparingTo("6.67");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK, ok("a"), ok("b")))).isEqualByComparingTo("6.67");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK))).isEqualByComparingTo("0.00");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK, ok("a"), bad("a"), ok("b")))).isEqualByComparingTo("3.33");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.OK, ok("a"), ok("zzz"), ok("outside")))).isEqualByComparingTo("3.33");
        assertThat(LabScore.ofSteps(ids, result(LabRunOutcome.SESSION_GONE, ok("a")))).isEqualByComparingTo("0.00");
        assertThat(LabScore.ofSteps(List.of(), result(LabRunOutcome.OK, ok("a")))).isEqualByComparingTo("0.00");
        assertThat(LabScore.passedSteps(ids, result(LabRunOutcome.OK, ok("a"), bad("b")))).isEqualTo(1);
        assertThat(LabScore.passes(new BigDecimal("6.67"), new BigDecimal("5.00"))).isTrue();
    }

    private static LabRunResult.Step ok(String id) {
        return new LabRunResult.Step(id, true, "fine", 10);
    }

    private static LabRunResult.Step bad(String id) {
        return new LabRunResult.Step(id, false, "not yet", 10);
    }

    private static LabRunResult result(LabRunOutcome outcome, LabRunResult.Step... steps) {
        return new LabRunResult(outcome, null, null, List.of(), Instant.now(), Instant.now(), List.of(), null, List.of(steps), null);
    }
}
