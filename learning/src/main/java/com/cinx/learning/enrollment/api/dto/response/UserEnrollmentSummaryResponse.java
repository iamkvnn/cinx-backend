package com.cinx.learning.enrollment.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** The enrolment figures of one learner, for the admin's user page. */
public record UserEnrollmentSummaryResponse(
        @Schema(example = "4")
        long enrolledCourseCount
) {
}
