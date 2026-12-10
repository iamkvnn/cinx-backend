package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface LabAttemptJpaRepository extends JpaRepository<LabAttemptJpaEntity, String> {
    Optional<LabAttemptJpaEntity> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);

    List<LabAttemptJpaEntity> findByUserIdAndLessonIdAndPurposeInOrderByCreatedAtDesc(
            String userId, String lessonId, Collection<LabAttemptPurpose> purposes, Limit limit);

    List<LabAttemptJpaEntity> findByReleaseId(String releaseId);

    boolean existsByUserIdAndLessonIdAndStatusIn(String userId, String lessonId, Collection<LabAttemptStatus> statuses);

    long countByUserIdAndCreatedAtGreaterThanEqual(String userId, LocalDateTime since);

    long countByUserIdAndLessonIdAndPurposeAndStatusIn(String userId, String lessonId, LabAttemptPurpose purpose, Collection<LabAttemptStatus> statuses);

    Optional<LabAttemptJpaEntity> findFirstByUserIdAndLessonIdAndPurposeAndStatusOrderByScoreDescCreatedAtAsc(
            String userId, String lessonId, LabAttemptPurpose purpose, LabAttemptStatus status);

    List<LabAttemptJpaEntity> findByStatusInAndCreatedAtBeforeOrderByCreatedAtAsc(
            Collection<LabAttemptStatus> statuses, LocalDateTime createdBefore, Limit limit);

    @Query("select a.releaseId, count(distinct a.userId) from LabAttempt a where a.releaseId in :releaseIds and a.purpose in :purposes group by a.releaseId")
    List<Object[]> countUsersByRelease(@Param("releaseIds") Collection<String> releaseIds, @Param("purposes") Collection<LabAttemptPurpose> purposes);

    @Modifying
    @Query("delete from LabAttempt a where a.lessonId in :lessonIds")
    void deleteByLessonIdIn(@Param("lessonIds") Collection<String> lessonIds);
}
