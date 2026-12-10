package com.cinx.learning.lab.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Port for the stored machine sessions. Every method that changes admission is called with {@link LabSessionGate} held. */
public interface LabSessionRepository {
    Optional<LabSession> findById(String id);

    /** Locks the row for the rest of the transaction */
    Optional<LabSession> findByIdForUpdate(String id);

    /** The user's session that is QUEUED, STARTING or READY, if any */
    Optional<LabSession> findLiveByUser(String userId);

    /** The learner's newest LEARN session for the lesson in any status, the last ended or failed one included */
    Optional<LabSession> findLatestLearnSession(String userId, String lessonId);

    /** Sessions that hold a machine: STARTING or READY */
    long countRunning();

    /** QUEUED sessions, longest waiting first */
    List<LabSession> findQueued(int limit);

    /** QUEUED sessions that entered the queue before this one, plus one: its 1-based place */
    long queuePosition(LabSession session);

    /** READY sessions whose machine should have been removed before the instant */
    List<LabSession> findReadyExpiredBefore(LocalDateTime instant, int limit);

    List<LabSession> findStartingSince(LocalDateTime instant, int limit);

    /** A learner's READY sessions ending at or before the instant that have not had their last warning yet, soonest first */
    List<LabSession> findLearnersToWarn(LocalDateTime endingBefore, int lastWarning, int limit);

    /** QUEUED sessions whose page has not asked since the instant */
    List<LabSession> findQueuedNotSeenSince(LocalDateTime instant, int limit);

    /** Records that the learner's page asked; a finished session is left alone and no lock version moves */
    void touch(String id, LocalDateTime now);

    LabSession save(LabSession session);
}
