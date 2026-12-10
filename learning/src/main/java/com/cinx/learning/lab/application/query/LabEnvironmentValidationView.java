package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * An ENVIRONMENT's check of one draft content; {@code contentHash} tells whether it is the current draft's. {@code phase} is
 * where the check got to, null before the runner reported.
 */
public record LabEnvironmentValidationView(
        String id,
        String contentHash,
        LabCheckStatus status,
        String phase,
        Setup setup,
        List<Step> steps,
        List<Issue> issues,
        Long durationMs,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {

    public record Setup(boolean ok, String log, long timeMs) {
    }

    public record Step(String stepId, Boolean before, String beforeMessage, Boolean solveOk, String solveLog, Boolean after, String afterMessage) {
    }

    public record Issue(LabCheck.IssueCode code, String stepId, String detail) {
    }
}
