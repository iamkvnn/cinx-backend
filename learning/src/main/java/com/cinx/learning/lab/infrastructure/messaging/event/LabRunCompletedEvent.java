package com.cinx.learning.lab.infrastructure.messaging.event;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.time.Instant;
import java.util.List;

/** Payload of {@code LabRunCompleted} v1 (runner → learning); the event id travels in the {@code eventId} header. {@code tests} and {@code buildLog} are a PROJECT's; {@code steps} and {@code environmentCheck} an ENVIRONMENT's. */
public record LabRunCompletedEvent(
        String attemptId,
        String outcome,
        String compileOutput,
        String customOutput,
        List<CaseResult> cases,
        Instant startedAt,
        Instant finishedAt,
        List<TestResult> tests,
        String buildLog,
        List<StepResult> steps,
        EnvironmentCheck environmentCheck) {

    @JsonCreator
    public LabRunCompletedEvent {
    }

    public LabRunCompletedEvent(String attemptId, String outcome, String compileOutput, String customOutput, List<CaseResult> cases,
                                Instant startedAt, Instant finishedAt, List<TestResult> tests, String buildLog) {
        this(attemptId, outcome, compileOutput, customOutput, cases, startedAt, finishedAt, tests, buildLog, null, null);
    }

    public LabRunCompletedEvent(String attemptId, String outcome, String compileOutput, String customOutput, List<CaseResult> cases,
                                Instant startedAt, Instant finishedAt) {
        this(attemptId, outcome, compileOutput, customOutput, cases, startedAt, finishedAt, null, null, null, null);
    }

    /** An ENVIRONMENT submit's task result */
    public record StepResult(String stepId, boolean passed, String message, long timeMs) {
    }

    /** An ENVIRONMENT check, phase by phase; a step's before, solveOk and after are null when that phase did not run */
    public record EnvironmentCheck(boolean setupOk, String setupLog, long setupMs, List<CheckStep> steps) {
    }

    public record CheckStep(String stepId, Boolean before, String beforeMessage, Boolean solveOk, String solveLog, Boolean after,
                            String afterMessage) {
    }

    /** A PROJECT's unit test; {@code status} is a LabTestStatus name */
    public record TestResult(String testId, String file, String name, String status, long timeMs, String message) {
    }

    public record CaseResult(String caseId, String status, long timeMs, long memoryKb, String stdout, String stderr) {
    }
}
