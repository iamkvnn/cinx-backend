package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;

import java.time.LocalDateTime;

/**
 * A release learners got or may get; {@code version} counts them from 1, {@code learners} those who ran or submitted on it.
 * A ROOT release waits as VALIDATED with {@code reviewStatus} PENDING_REVIEW; {@code reviewReason} is the admin's on REJECTED.
 */
public record LabReleaseView(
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
