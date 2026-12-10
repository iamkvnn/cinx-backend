package com.cinx.learning.lab.domain;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.time.Instant;
import java.util.List;

/**
 * What the runner reported for one attempt ({@code LabRunCompleted} v1); every case or test, hidden ones included.
 * {@code tests} and {@code buildLog} are a PROJECT's; {@code steps} and {@code environmentCheck} an ENVIRONMENT's.
 */
public record LabRunResult(
        LabRunOutcome outcome,
        String compileOutput,
        String customOutput,
        List<Case> cases,
        Instant startedAt,
        Instant finishedAt,
        List<Test> tests,
        String buildLog,
        List<Step> steps,
        LabCheck.Environment environmentCheck) {

    @JsonCreator
    public LabRunResult {
        cases = cases == null ? List.of() : List.copyOf(cases);
        tests = tests == null ? List.of() : List.copyOf(tests);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public LabRunResult(LabRunOutcome outcome, String compileOutput, String customOutput, List<Case> cases, Instant startedAt,
                        Instant finishedAt, List<Test> tests, String buildLog) {
        this(outcome, compileOutput, customOutput, cases, startedAt, finishedAt, tests, buildLog, List.of(), null);
    }

    public LabRunResult(LabRunOutcome outcome, String compileOutput, String customOutput, List<Case> cases, Instant startedAt,
                        Instant finishedAt) {
        this(outcome, compileOutput, customOutput, cases, startedAt, finishedAt, List.of(), null);
    }

    /** One task's check in a learner's machine (ENVIRONMENT submit); {@code message} is the check script's stdout, cut */
    public record Step(String stepId, boolean passed, String message, long timeMs) {
    }

    public record Case(String caseId, LabCaseStatus status, long timeMs, long memoryKb, String stdout, String stderr) {
    }

    /** One unit test of a PROJECT; {@code testId} is "&lt;file&gt;::&lt;name path&gt;" as the stack's report names it */
    public record Test(String testId, String file, String name, LabTestStatus status, long timeMs, String message) {
    }
}
