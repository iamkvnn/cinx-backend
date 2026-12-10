package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class LabSessionRepositoryAdapter implements LabSessionRepository {
    private static final List<LabSession.Status> LIVE = List.of(LabSession.Status.QUEUED, LabSession.Status.STARTING, LabSession.Status.READY);
    private static final List<LabSession.Status> RUNNING = List.of(LabSession.Status.STARTING, LabSession.Status.READY);

    private final LabSessionJpaRepository jpa;
    private final LabSessionPersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<LabSession> findById(String id) {
        return jpa.findById(id).map(mapper::toDomain);
    }

    @Override
    @Transactional
    public Optional<LabSession> findByIdForUpdate(String id) {
        return jpa.findByIdForUpdate(id).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabSession> findLiveByUser(String userId) {
        return jpa.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(userId, LIVE).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabSession> findLatestLearnSession(String userId, String lessonId) {
        return jpa.findFirstByUserIdAndLessonIdAndPurposeOrderByCreatedAtDesc(userId, lessonId, LabSession.Purpose.LEARN).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public long countRunning() {
        return jpa.countByStatusIn(RUNNING);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabSession> findQueued(int limit) {
        return jpa.findByStatusOrderByQueuedAtAscIdAsc(LabSession.Status.QUEUED, Limit.of(limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long queuePosition(LabSession session) {
        return jpa.countQueuedBefore(LabSession.Status.QUEUED, session.getQueuedAt(), session.getId()) + 1;
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabSession> findReadyExpiredBefore(LocalDateTime instant, int limit) {
        return jpa.findByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(LabSession.Status.READY, instant, Limit.of(limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabSession> findLearnersToWarn(LocalDateTime endingBefore, int lastWarning, int limit) {
        return jpa.findToWarn(LabSession.Status.READY, LabSession.Purpose.LEARN, endingBefore, lastWarning, Limit.of(limit)).stream()
                .map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabSession> findStartingSince(LocalDateTime instant, int limit) {
        return jpa.findByStatusAndStartingAtBeforeOrderByStartingAtAsc(LabSession.Status.STARTING, instant, Limit.of(limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabSession> findQueuedNotSeenSince(LocalDateTime instant, int limit) {
        return jpa.findByStatusAndLastSeenAtBeforeOrderByLastSeenAtAsc(LabSession.Status.QUEUED, instant, Limit.of(limit)).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional
    public void touch(String id, LocalDateTime now) {
        jpa.touch(id, now, LIVE);
    }

    /** Inserts a new session, or writes the changes onto the stored row and leaves the lock version to the store. */
    @Override
    @Transactional
    public LabSession save(LabSession session) {
        LabSessionJpaEntity stored = session.getId() == null ? null : jpa.findById(session.getId()).orElse(null);
        if (stored == null) {
            return mapper.toDomain(jpa.save(mapper.toEntity(session)));
        }
        mapper.update(stored, session);
        return mapper.toDomain(jpa.save(stored));
    }
}
