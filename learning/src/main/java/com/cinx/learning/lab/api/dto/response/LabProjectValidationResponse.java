package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabTestStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A PROJECT's check of one draft content (the web's {@code LabProjectValidation}). {@code tests} are the solution's list;
 * a status is null while that run is pending.
 */
public record LabProjectValidationResponse(
        String id,
        String contentHash,
        LabCheckStatus status,
        List<Test> tests,
        LabRunOutcome solutionOutcome,
        LabRunOutcome starterOutcome,
        String buildLog,
        List<Issue> issues,
        Long durationMs,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) implements LabValidationPayload {

    @Schema(name = "LabProjectCheckTest")
    public record Test(String id, String file, String name, boolean hidden, LabTestStatus solution, LabTestStatus starter, String message) {
    }

    @Schema(name = "LabProjectCheckIssue")
    public record Issue(LabCheck.IssueCode code, String file, String testId, String detail) {
    }
}
