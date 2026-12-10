package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabKind;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** What the CozX lab tutor reads about the learner's lab: only what their own page shows (BR-LAB-32) */
public record LabTutorContextResponse(
        String lessonId,
        String courseId,
        String lessonTitle,
        LabKind kind,
        String statement,
        List<String> items,
        Attempt latest) {

    @Schema(name = "LabTutorContextAttempt")
    public record Attempt(String id, LabAttemptPurpose purpose, BigDecimal score, Boolean passed, String log, List<Failure> failures,
                          LocalDateTime createdAt) {
    }

    @Schema(name = "LabTutorContextFailure")
    public record Failure(String name, String status, String message) {
    }
}
