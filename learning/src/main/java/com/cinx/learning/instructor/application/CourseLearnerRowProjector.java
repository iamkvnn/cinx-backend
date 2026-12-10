package com.cinx.learning.instructor.application;

import com.cinx.learning.instructor.application.query.CourseLearnersView.CertificateState;
import com.cinx.learning.shared.application.CourseLearnerChanges;
import com.cinx.learning.shared.domain.CertificateStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Keeps the per-learner read model current from the features that own the facts. A failure here is logged and never
 * reaches the caller: a grant, a progress update or a heartbeat must not fail because a read model row did not move.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CourseLearnerRowProjector implements CourseLearnerChanges {
    private final CourseLearnerRows rows;

    @Override
    public void joined(String courseId, String userId, LocalDateTime joinedAt) {
        guarded("joined", courseId, userId, () -> rows.joined(courseId, userId, joinedAt));
    }

    @Override
    public void progressChanged(String courseId, String userId, Integer completedItems, Integer totalItems, Double avgScore) {
        guarded("progress", courseId, userId, () -> rows.progress(courseId, userId,
                completedItems == null ? 0 : completedItems, totalItems == null ? 0 : totalItems, avgScore));
    }

    @Override
    public void activityRecorded(String courseId, String userId, LocalDateTime at, long addedSeconds) {
        guarded("activity", courseId, userId, () -> rows.activity(courseId, userId, at, addedSeconds));
    }

    @Override
    public void certificateChanged(String courseId, String userId, String requestId, CertificateStatus status) {
        guarded("certificate", courseId, userId, () -> rows.certificate(courseId, userId, stateOf(status), requestId));
    }

    static CertificateState stateOf(CertificateStatus status) {
        if (status == null) return CertificateState.NONE;
        return switch (status) {
            case PENDING -> CertificateState.PENDING;
            case APPROVED -> CertificateState.ISSUED;
            default -> CertificateState.REJECTED;
        };
    }

    private void guarded(String what, String courseId, String userId, Runnable change) {
        if (courseId == null || userId == null) return;
        try {
            change.run();
        } catch (RuntimeException failure) {
            log.warn("Learner read model not updated what={} courseId={} userId={}", what, courseId, userId, failure);
        }
    }
}
