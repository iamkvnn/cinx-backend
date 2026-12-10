package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The check of one draft content (the web's {@code LabValidation}). It is the current draft's when {@code contentHash}
 * equals the draft's; a language's {@code starter} or {@code solution} is null while it runs (or, for the solution, when
 * the language has none).
 */
public record LabCheckResponse(
        String id,
        String contentHash,
        LabCheckStatus status,
        List<Issue> issues,
        List<Language> languages,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) implements LabValidationPayload {

    @Schema(name = "LabCheckIssue")
    public record Issue(LabCheck.IssueCode code, String runtimeId, String caseId, LabCaseStatus caseStatus, String detail) {
    }

    @Schema(name = "LabCheckLanguage")
    public record Language(String runtimeId, boolean hasSolution, Result starter, Result solution) {
    }

    @Schema(name = "LabCheckResult")
    public record Result(int passed, int total, boolean ok, long slowestMs, String compileOutput, List<Failure> failures) {
    }

    @Schema(name = "LabCheckFailure")
    public record Failure(String caseId, LabCaseStatus status, String stdout) {
    }
}
