package com.cinx.learning.instructor.infrastructure.persistence;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

interface CourseLearnerRowJpaRepository extends JpaRepository<CourseLearnerRowJpaEntity, String> {
    String COMPLETED = "(r.totalItems > 0 AND r.completedItems >= r.totalItems)";

    @Modifying
    @Query(value = """
            INSERT INTO course_learner_row (id, course_id, user_id, joined_at)
            VALUES (:id, :courseId, :userId, :joinedAt)
            ON DUPLICATE KEY UPDATE joined_at = :joinedAt
            """, nativeQuery = true)
    void upsertJoined(@Param("id") String id, @Param("courseId") String courseId, @Param("userId") String userId,
                      @Param("joinedAt") LocalDateTime joinedAt);

    @Modifying
    @Query(value = """
            INSERT INTO course_learner_row (id, course_id, user_id, progress_percent, completed_items, total_items, avg_score)
            VALUES (:id, :courseId, :userId, :percent, :completed, :total, :avgScore)
            ON DUPLICATE KEY UPDATE progress_percent = :percent, completed_items = :completed, total_items = :total,
                                    avg_score = :avgScore
            """, nativeQuery = true)
    void upsertProgress(@Param("id") String id, @Param("courseId") String courseId, @Param("userId") String userId,
                        @Param("percent") int percent, @Param("completed") int completed, @Param("total") int total,
                        @Param("avgScore") Double avgScore);

    @Modifying
    @Query(value = """
            INSERT INTO course_learner_row (id, course_id, user_id, last_activity_at, active_seconds)
            VALUES (:id, :courseId, :userId, :at, :seconds)
            ON DUPLICATE KEY UPDATE last_activity_at = GREATEST(COALESCE(last_activity_at, :at), :at),
                                    active_seconds = active_seconds + :seconds
            """, nativeQuery = true)
    void upsertActivity(@Param("id") String id, @Param("courseId") String courseId, @Param("userId") String userId,
                        @Param("at") LocalDateTime at, @Param("seconds") long seconds);

    @Modifying
    @Query(value = """
            INSERT INTO course_learner_row (id, course_id, user_id, certificate_state, certificate_request_id)
            VALUES (:id, :courseId, :userId, :state, :requestId)
            ON DUPLICATE KEY UPDATE certificate_state = :state, certificate_request_id = :requestId
            """, nativeQuery = true)
    void upsertCertificate(@Param("id") String id, @Param("courseId") String courseId, @Param("userId") String userId,
                           @Param("state") String state, @Param("requestId") String requestId);

    @Modifying
    @Query("""
            UPDATE CourseLearnerRow r
            SET r.name = :name, r.nameFolded = :folded, r.avatarUrl = :avatarUrl, r.nameCheckedAt = :checkedAt
            WHERE r.id = :id
            """)
    void updateName(@Param("id") String id, @Param("name") String name, @Param("folded") String folded,
                    @Param("avatarUrl") String avatarUrl, @Param("checkedAt") LocalDateTime checkedAt);

    @Query("SELECT r.userId FROM CourseLearnerRow r WHERE r.courseId = :courseId AND r.joinedAt IS NOT NULL AND r.nameCheckedAt IS NULL")
    List<String> findUserIdsWithoutName(@Param("courseId") String courseId);

    /** {@code segment} is ALL, COMPLETED, INACTIVE or ACTIVE; a learner is inactive when not completed and silent since {@code inactiveBefore}. */
    @Query("SELECT r FROM CourseLearnerRow r WHERE r.courseId = :courseId AND r.joinedAt IS NOT NULL"
            + " AND (:needle IS NULL OR r.nameFolded LIKE :needle)"
            + " AND (:segment = 'ALL'"
            + "  OR (:segment = 'COMPLETED' AND " + COMPLETED + ")"
            + "  OR (:segment = 'INACTIVE' AND NOT " + COMPLETED + " AND (r.lastActivityAt IS NULL OR r.lastActivityAt < :inactiveBefore))"
            + "  OR (:segment = 'ACTIVE' AND NOT " + COMPLETED + " AND r.lastActivityAt >= :inactiveBefore))")
    Page<CourseLearnerRowJpaEntity> search(@Param("courseId") String courseId, @Param("needle") String needle,
                                           @Param("segment") String segment,
                                           @Param("inactiveBefore") LocalDateTime inactiveBefore, Pageable pageable);

    /** One row: all, completed, inactive, joined after {@code joinedAfter}. */
    @Query("SELECT COUNT(r),"
            + " COALESCE(SUM(CASE WHEN " + COMPLETED + " THEN 1 ELSE 0 END), 0),"
            + " COALESCE(SUM(CASE WHEN NOT " + COMPLETED + " AND (r.lastActivityAt IS NULL OR r.lastActivityAt < :inactiveBefore) THEN 1 ELSE 0 END), 0),"
            + " COALESCE(SUM(CASE WHEN r.joinedAt > :joinedAfter THEN 1 ELSE 0 END), 0)"
            + " FROM CourseLearnerRow r WHERE r.courseId = :courseId AND r.joinedAt IS NOT NULL")
    List<Object[]> totals(@Param("courseId") String courseId, @Param("inactiveBefore") LocalDateTime inactiveBefore,
                          @Param("joinedAfter") LocalDateTime joinedAfter);
}
