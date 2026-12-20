package com.cinx.learning.certificate.api.dto.response;

import java.time.Instant;
import java.util.List;

public record CertificateConditionsResponse(
        String courseId,
        int minCompletionPercent,
        double minQuizScore,
        double minAssignmentScore,
        double minLabScore,
        boolean autoApprove,
        Instant updatedAt
) {
    /** The saved conditions and how many pending requests they approved at once. */
    public record Saved(CertificateConditionsResponse conditions, int autoApproved) {
    }

    public record Impact(int pending, int eligible) {
    }

    public record BatchResult(List<Result> results) {
    }

    public record Result(String requestId, boolean ok, String error) {
    }
}
