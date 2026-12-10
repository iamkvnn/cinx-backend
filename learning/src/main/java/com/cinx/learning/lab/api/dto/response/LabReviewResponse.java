package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabReviewStatus;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A ROOT lab release in the admin review queue. A list row stops at {@code reviewReason}; opening one release adds
 * {@code statement} to {@code previousReleaseId}, the scripts the admin reads before approving.
 */
public record LabReviewResponse(
        String releaseId,
        int version,
        String courseId,
        String courseTitle,
        String lessonId,
        String lessonTitle,
        String instructorId,
        String instructorName,
        String imageId,
        LocalDateTime submittedAt,
        LabReviewStatus reviewStatus,
        LocalDateTime reviewedAt,
        String reviewerId,
        String reviewReason,
        @JsonInclude(JsonInclude.Include.NON_NULL) String statement,
        @JsonInclude(JsonInclude.Include.NON_NULL) String setupScript,
        @JsonInclude(JsonInclude.Include.NON_NULL) LabRecipeResponse recipe,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Step> steps,
        @JsonInclude(JsonInclude.Include.NON_NULL) String previousReleaseId) {

    @Schema(name = "LabReviewStep")
    public record Step(String id, String title, String body, String checkScript, String solveScript) {
    }
}
