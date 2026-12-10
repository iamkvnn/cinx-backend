package com.cinx.user.friend.infrastructure.persistence;

import com.cinx.user.friend.domain.FriendRequestStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

interface FriendRequestJpaRepository extends JpaRepository<FriendRequestJpaEntity, String> {
    Optional<FriendRequestJpaEntity> findFirstByFromUserIdAndToUserIdAndStatus(String fromUserId, String toUserId,
                                                                               FriendRequestStatus status);

    List<FriendRequestJpaEntity> findByToUserIdAndStatusOrderByCreatedAtDesc(String toUserId, FriendRequestStatus status);

    List<FriendRequestJpaEntity> findByFromUserIdAndStatusOrderByCreatedAtDesc(String fromUserId, FriendRequestStatus status);

    @Query("""
            select r from FriendRequestJpaEntity r
            where r.status = :status
              and ((r.fromUserId = :userId and r.toUserId in :others) or (r.toUserId = :userId and r.fromUserId in :others))
            """)
    List<FriendRequestJpaEntity> findBetween(@Param("userId") String userId, @Param("others") Collection<String> others,
                                             @Param("status") FriendRequestStatus status);

    boolean existsByFromUserIdAndToUserIdAndStatusAndRespondedAtAfter(String fromUserId, String toUserId,
                                                                       FriendRequestStatus status, LocalDateTime since);

    long countByFromUserIdAndCreatedAtAfter(String fromUserId, LocalDateTime since);
}
