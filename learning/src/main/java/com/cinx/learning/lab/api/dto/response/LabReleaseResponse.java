package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;

import java.time.LocalDateTime;

/**
 * A release learners got or may get; {@code version} counts from 1 in publishing order. A ROOT release waits with
 * {@code reviewStatus} PENDING_REVIEW; {@code reviewReason} is the admin's on REJECTED.
 */
public record LabReleaseResponse(
        String id,
        int version,
        String contentHash,
        LabReleaseStatus status,
        LocalDateTime createdAt,
        LocalDateTime publishedAt,
        long learners,
        LabReviewStatus reviewStatus,
        String reviewReason) {
}
