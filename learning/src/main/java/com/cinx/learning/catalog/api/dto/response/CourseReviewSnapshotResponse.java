package com.cinx.learning.catalog.api.dto.response;

/**
 * GET /internal/courses/{id}/review-snapshot: what an admin reviewer reads, in one answer, for the assistant's
 * background course check. ownerId is the instructor whose plan pays for the check; no email is included.
 */
public record CourseReviewSnapshotResponse(
        String courseId,
        String ownerId,
        CourseResponse draft,
        CourseCurriculumResponse curriculum,
        DraftChanges changes,
        CourseReadiness readiness
) {
}
