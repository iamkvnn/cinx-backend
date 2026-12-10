package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * An ENVIRONMENT's check of one draft content (the web's {@code LabEnvironmentValidation}); it is the current draft's when
 * {@code contentHash} equals the draft's. {@code phase} is SETUP, BEFORE, SOLVE or AFTER, null before the runner reported.
 */
public record LabEnvironmentValidationResponse(
        String id,
        String contentHash,
        LabCheckStatus status,
        String phase,
        Setup setup,
        List<Step> steps,
        List<Issue> issues,
        Long durationMs,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) implements LabValidationPayload {

    @Schema(name = "LabEnvironmentCheckSetup")
    public record Setup(boolean ok, String log, long timeMs) {
    }

    @Schema(name = "LabEnvironmentCheckStep")
    public record Step(String stepId, Boolean before, String beforeMessage, Boolean solveOk, String solveLog, Boolean after, String afterMessage) {
    }

    @Schema(name = "LabEnvironmentCheckIssue")
    public record Issue(LabCheck.IssueCode code, String stepId, String detail) {
    }
}
