package com.cinx.user.friend.infrastructure.persistence;

import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.user.friend.domain.FriendRequest;
import com.cinx.user.friend.domain.FriendRequestRepository;
import com.cinx.user.friend.domain.FriendRequestStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
class FriendRequestRepositoryAdapter implements FriendRequestRepository {
    private final FriendRequestJpaRepository jpa;

    @Override
    public Optional<FriendRequest> findById(String id) {
        return jpa.findById(id).map(FriendRequestRepositoryAdapter::toDomain);
    }

    @Override
    public Optional<FriendRequest> findPending(String fromUserId, String toUserId) {
        return jpa.findFirstByFromUserIdAndToUserIdAndStatus(fromUserId, toUserId, FriendRequestStatus.PENDING)
                .map(FriendRequestRepositoryAdapter::toDomain);
    }

    @Override
    public List<FriendRequest> findPendingTo(String userId) {
        return jpa.findByToUserIdAndStatusOrderByCreatedAtDesc(userId, FriendRequestStatus.PENDING).stream()
                .map(FriendRequestRepositoryAdapter::toDomain).toList();
    }

    @Override
    public List<FriendRequest> findPendingFrom(String userId) {
        return jpa.findByFromUserIdAndStatusOrderByCreatedAtDesc(userId, FriendRequestStatus.PENDING).stream()
                .map(FriendRequestRepositoryAdapter::toDomain).toList();
    }

    @Override
    public List<FriendRequest> findPendingBetween(String userId, Collection<String> others) {
        if (others.isEmpty()) {
            return List.of();
        }
        return jpa.findBetween(userId, others, FriendRequestStatus.PENDING).stream()
                .map(FriendRequestRepositoryAdapter::toDomain).toList();
    }

    @Override
    public boolean declinedAfter(String fromUserId, String toUserId, LocalDateTime since) {
        return jpa.existsByFromUserIdAndToUserIdAndStatusAndRespondedAtAfter(fromUserId, toUserId,
                FriendRequestStatus.DECLINED, since);
    }

    @Override
    public long countSentAfter(String fromUserId, LocalDateTime since) {
        return jpa.countByFromUserIdAndCreatedAtAfter(fromUserId, since);
    }

    @Override
    public FriendRequest save(FriendRequest request) {
        if (request.getId() == null) {
            FriendRequestJpaEntity row = new FriendRequestJpaEntity();
            row.setFromUserId(request.getFromUserId());
            row.setToUserId(request.getToUserId());
            row.setStatus(request.getStatus());
            row.setCreatedAt(request.getCreatedAt());
            row.setRespondedAt(request.getRespondedAt());
            try {
                // flushed now so the pending-pair key answers here, as a 409, rather than at commit
                return toDomain(jpa.saveAndFlush(row));
            } catch (DataIntegrityViolationException e) {
                throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "A friend request is already pending");
            }
        }
        FriendRequestJpaEntity row = jpa.findById(request.getId())
                .orElseThrow(() -> new IllegalStateException("Friend request " + request.getId() + " is gone"));
        row.setStatus(request.getStatus());
        row.setRespondedAt(request.getRespondedAt());
        return toDomain(jpa.save(row));
    }

    private static FriendRequest toDomain(FriendRequestJpaEntity row) {
        return new FriendRequest(row.getId(), row.getFromUserId(), row.getToUserId(), row.getStatus(),
                row.getCreatedAt(), row.getRespondedAt());
    }
}
