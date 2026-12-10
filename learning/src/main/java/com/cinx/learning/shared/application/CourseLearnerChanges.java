package com.cinx.learning.shared.application;

import com.cinx.learning.shared.domain.CertificateStatus;

import java.time.LocalDateTime;

/**
 * Hook: the features that own a learner's facts in a course tell whoever keeps a per-learner read model.
 * The instructor feature implements it; a caller with no implementation wired uses {@link #NONE}.
 */
public interface CourseLearnerChanges {
    CourseLearnerChanges NONE = new CourseLearnerChanges() {
    };

    default void joined(String courseId, String userId, LocalDateTime joinedAt) {
    }

    default void progressChanged(String courseId, String userId, Integer completedItems, Integer totalItems, Double avgScore) {
    }

    default void activityRecorded(String courseId, String userId, LocalDateTime at, long addedSeconds) {
    }

    default void certificateChanged(String courseId, String userId, String requestId, CertificateStatus status) {
    }
}
