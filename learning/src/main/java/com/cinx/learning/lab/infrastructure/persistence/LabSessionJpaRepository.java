package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface LabSessionJpaRepository extends JpaRepository<LabSessionJpaEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from LabSession s where s.id = :id")
    Optional<LabSessionJpaEntity> findByIdForUpdate(@Param("id") String id);

    Optional<LabSessionJpaEntity> findFirstByUserIdAndStatusInOrderByCreatedAtDesc(String userId, Collection<LabSession.Status> statuses);

    Optional<LabSessionJpaEntity> findFirstByUserIdAndLessonIdAndPurposeOrderByCreatedAtDesc(String userId, String lessonId, LabSession.Purpose purpose);

    long countByStatusIn(Collection<LabSession.Status> statuses);

    List<LabSessionJpaEntity> findByStatusOrderByQueuedAtAscIdAsc(LabSession.Status status, Limit limit);

    @Query("select count(s) from LabSession s where s.status = :status and (s.queuedAt < :queuedAt or (s.queuedAt = :queuedAt and s.id < :id))")
    long countQueuedBefore(@Param("status") LabSession.Status status, @Param("queuedAt") LocalDateTime queuedAt, @Param("id") String id);

    List<LabSessionJpaEntity> findByStatusAndExpiresAtBeforeOrderByExpiresAtAsc(LabSession.Status status, LocalDateTime instant, Limit limit);

    @Query("select s from LabSession s where s.status = :status and s.purpose = :purpose and s.expiresAt <= :before"
            + " and (s.warnedMinutes is null or s.warnedMinutes > :last) order by s.expiresAt asc")
    List<LabSessionJpaEntity> findToWarn(@Param("status") LabSession.Status status, @Param("purpose") LabSession.Purpose purpose,
                                         @Param("before") LocalDateTime before, @Param("last") int last, Limit limit);

    List<LabSessionJpaEntity> findByStatusAndStartingAtBeforeOrderByStartingAtAsc(LabSession.Status status, LocalDateTime instant, Limit limit);

    List<LabSessionJpaEntity> findByStatusAndLastSeenAtBeforeOrderByLastSeenAtAsc(LabSession.Status status, LocalDateTime instant, Limit limit);

    @Modifying
    @Query("update LabSession s set s.lastSeenAt = :now where s.id = :id and s.status in :statuses")
    void touch(@Param("id") String id, @Param("now") LocalDateTime now, @Param("statuses") Collection<LabSession.Status> statuses);
}
