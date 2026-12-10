package com.cinx.user.friend.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDateTime;

/** One person asking another to be friends. Times are UTC. */
@Getter
@Builder
@AllArgsConstructor
public class FriendRequest {
    private final String id;
    private final String fromUserId;
    private final String toUserId;
    private FriendRequestStatus status;
    private final LocalDateTime createdAt;
    private LocalDateTime respondedAt;

    public static FriendRequest pending(String fromUserId, String toUserId, LocalDateTime now) {
        return new FriendRequest(null, fromUserId, toUserId, FriendRequestStatus.PENDING, now, null);
    }

    public boolean isPending() {
        return status == FriendRequestStatus.PENDING;
    }

    /** Still open and addressed to this user, who may accept or decline it. */
    public boolean isPendingTo(String userId) {
        return isPending() && toUserId.equals(userId);
    }

    /** Still open and sent by this user, who may cancel it. */
    public boolean isPendingFrom(String userId) {
        return isPending() && fromUserId.equals(userId);
    }

    public void accept(LocalDateTime now) {
        close(FriendRequestStatus.ACCEPTED, now);
    }

    public void decline(LocalDateTime now) {
        close(FriendRequestStatus.DECLINED, now);
    }

    public void cancel(LocalDateTime now) {
        close(FriendRequestStatus.CANCELLED, now);
    }

    private void close(FriendRequestStatus next, LocalDateTime now) {
        if (!isPending()) {
            throw new IllegalStateException("Friend request " + id + " is already " + status);
        }
        status = next;
        respondedAt = now;
    }
}
