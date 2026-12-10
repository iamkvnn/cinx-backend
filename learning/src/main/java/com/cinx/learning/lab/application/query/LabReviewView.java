package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabReviewStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A ROOT release in an admin's review queue. {@code detail} is set only when one release is opened: the scripts the admin reads
 * before approving them.
 */
public record LabReviewView(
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
        Detail detail) {

    public record Detail(String statement, String setupScript, LabRecipe recipe, List<Step> steps, String previousReleaseId) {
    }

    public record Step(String id, String title, String body, String checkScript, String solveScript) {
    }
}
