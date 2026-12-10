package com.cinx.learning.catalog.infrastructure.persistence;

import com.cinx.learning.catalog.domain.AiBuildStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface AiLessonBuildJpaRepository extends JpaRepository<AiLessonBuildJpaEntity, String> {
    Optional<AiLessonBuildJpaEntity> findByIdAndLessonId(String id, String lessonId);

    List<AiLessonBuildJpaEntity> findByLessonIdOrderByCreatedAtDesc(String lessonId);

    @Query("select b from AiLessonBuild b where b.courseId = :courseId and b.status = com.cinx.learning.catalog.domain.AiBuildStatus.ATTACHED order by b.createdAt desc")
    List<AiLessonBuildJpaEntity> findAttachedByCourseId(String courseId);

    boolean existsByLessonIdAndStatusIn(String lessonId, List<AiBuildStatus> statuses);

    @Query("select b from AiLessonBuild b where b.status in :statuses and b.finishedAt < :cutoff order by b.finishedAt asc")
    List<AiLessonBuildJpaEntity> findFinishedBefore(List<AiBuildStatus> statuses, LocalDateTime cutoff, Pageable page);

    @Query("select b from AiLessonBuild b where b.status in :statuses and b.updatedAt < :cutoff order by b.updatedAt asc")
    List<AiLessonBuildJpaEntity> findIdleSince(List<AiBuildStatus> statuses, LocalDateTime cutoff, Pageable page);
}
