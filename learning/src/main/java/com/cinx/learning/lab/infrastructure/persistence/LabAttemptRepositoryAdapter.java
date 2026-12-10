package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class LabAttemptRepositoryAdapter implements LabAttemptRepository {
    private static final List<LabAttemptStatus> IN_FLIGHT = List.of(LabAttemptStatus.QUEUED, LabAttemptStatus.RUNNING);

    private final LabAttemptJpaRepository jpa;
    private final LabAttemptPersistenceMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public Optional<LabAttempt> findById(String id) {
        return jpa.findById(id).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey) {
        return jpa.findByUserIdAndIdempotencyKey(userId, idempotencyKey).map(mapper::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabAttempt> findRecent(String userId, String lessonId, Collection<LabAttemptPurpose> purposes, int limit) {
        return jpa.findByUserIdAndLessonIdAndPurposeInOrderByCreatedAtDesc(userId, lessonId, purposes, Limit.of(limit))
                .stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabAttempt> findByReleaseId(String releaseId) {
        return jpa.findByReleaseId(releaseId).stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> countLearnersByRelease(Collection<String> releaseIds) {
        Map<String, Long> counts = new HashMap<>();
        if (releaseIds.isEmpty()) {
            return counts;
        }
        for (Object[] row : jpa.countUsersByRelease(releaseIds, List.of(LabAttemptPurpose.RUN, LabAttemptPurpose.SUBMIT))) {
            counts.put((String) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsInFlight(String userId, String lessonId) {
        return jpa.existsByUserIdAndLessonIdAndStatusIn(userId, lessonId, IN_FLIGHT);
    }

    @Override
    @Transactional(readOnly = true)
    public long countCreatedSince(String userId, LocalDateTime since) {
        return jpa.countByUserIdAndCreatedAtGreaterThanEqual(userId, since);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabAttempt> findStuck(Collection<LabAttemptStatus> statuses, LocalDateTime createdBefore, int limit) {
        return jpa.findByStatusInAndCreatedAtBeforeOrderByCreatedAtAsc(statuses, createdBefore, Limit.of(limit))
                .stream().map(mapper::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countSubmissions(String userId, String lessonId) {
        return jpa.countByUserIdAndLessonIdAndPurposeAndStatusIn(userId, lessonId, LabAttemptPurpose.SUBMIT,
                List.of(LabAttemptStatus.QUEUED, LabAttemptStatus.RUNNING, LabAttemptStatus.DONE));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LabAttempt> findBestSubmission(String userId, String lessonId) {
        return jpa.findFirstByUserIdAndLessonIdAndPurposeAndStatusOrderByScoreDescCreatedAtAsc(userId, lessonId,
                LabAttemptPurpose.SUBMIT, LabAttemptStatus.DONE).map(mapper::toDomain);
    }

    /** Inserts a new attempt, or writes the changes onto the stored row and leaves the lock version to the store. */
    @Override
    @Transactional
    public LabAttempt save(LabAttempt attempt) {
        LabAttemptJpaEntity stored = attempt.getId() == null ? null : jpa.findById(attempt.getId()).orElse(null);
        if (stored == null) {
            return mapper.toDomain(jpa.save(mapper.toEntity(attempt)));
        }
        mapper.update(stored, attempt);
        return mapper.toDomain(jpa.save(stored));
    }

    @Override
    @Transactional
    public void deleteByLessonIds(Collection<String> lessonIds) {
        if (!lessonIds.isEmpty()) {
            jpa.deleteByLessonIdIn(lessonIds);
        }
    }
}
