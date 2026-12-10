package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface LabReleaseJpaRepository extends JpaRepository<LabReleaseJpaEntity, String> {
    Optional<LabReleaseJpaEntity> findFirstByLessonIdAndContentHashOrderByNumberDesc(String lessonId, String contentHash);

    Optional<LabReleaseJpaEntity> findFirstByLessonIdOrderByNumberDesc(String lessonId);

    Optional<LabReleaseJpaEntity> findFirstByLessonIdAndValidationIsNotNullOrderByNumberDesc(String lessonId);

    Optional<LabReleaseJpaEntity> findFirstByLessonIdAndStatusOrderByNumberDesc(String lessonId, LabReleaseStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from LabRelease r where r.id = :id")
    Optional<LabReleaseJpaEntity> findByIdForUpdate(@Param("id") String id);

    List<LabReleaseJpaEntity> findByLessonIdAndStatusInOrderByNumberDesc(String lessonId, Collection<LabReleaseStatus> statuses);

    List<LabReleaseJpaEntity> findByLessonIdAndReviewStatusInOrderByNumberDesc(String lessonId, Collection<LabReviewStatus> statuses);

    Page<LabReleaseJpaEntity> findByReviewStatus(LabReviewStatus status, Pageable pageable);

    @Modifying
    @Query("delete from LabRelease r where r.lessonId in :lessonIds")
    void deleteByLessonIdIn(@Param("lessonIds") Collection<String> lessonIds);
}
