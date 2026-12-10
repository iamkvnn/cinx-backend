package com.cinx.learning.lab.domain;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Port for the stored lab attempts. */
public interface LabAttemptRepository {
    Optional<LabAttempt> findById(String id);

    Optional<LabAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    /** A learner's attempts on a lesson, newest first */
    List<LabAttempt> findRecent(String userId, String lessonId, Collection<LabAttemptPurpose> purposes, int limit);

    List<LabAttempt> findByReleaseId(String releaseId);

    /** Distinct learners (RUN or SUBMIT) per release */
    Map<String, Long> countLearnersByRelease(Collection<String> releaseIds);

    /** Whether the user has an attempt on the lesson still QUEUED or RUNNING */
    boolean existsInFlight(String userId, String lessonId);

    long countCreatedSince(String userId, LocalDateTime since);

    /** The learner's submissions on the lesson that count toward its limit: every one but those the runner failed */
    long countSubmissions(String userId, String lessonId);

    /** The best graded submission (highest score, earliest first) */
    Optional<LabAttempt> findBestSubmission(String userId, String lessonId);

    /** Attempts in one of the statuses created before the instant, for the sweeper */
    List<LabAttempt> findStuck(Collection<LabAttemptStatus> statuses, LocalDateTime createdBefore, int limit);

    LabAttempt save(LabAttempt attempt);

    void deleteByLessonIds(Collection<String> lessonIds);
}
