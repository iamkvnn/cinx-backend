package com.cinx.user.friend.domain;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port: where friend requests are stored. */
public interface FriendRequestRepository {
    Optional<FriendRequest> findById(String id);

    /** The open request from one user to the other, in that direction only. */
    Optional<FriendRequest> findPending(String fromUserId, String toUserId);

    /** Open requests addressed to the user, newest first. */
    List<FriendRequest> findPendingTo(String userId);

    /** Open requests the user sent, newest first. */
    List<FriendRequest> findPendingFrom(String userId);

    /** Open requests in either direction between the user and any of the others. */
    List<FriendRequest> findPendingBetween(String userId, Collection<String> others);

    /** Whether the recipient declined a request from the sender after {@code since}. */
    boolean declinedAfter(String fromUserId, String toUserId, LocalDateTime since);

    /** Requests the user created after {@code since}, whatever their status now. */
    long countSentAfter(String fromUserId, LocalDateTime since);

    /**
     * Stores the request and returns it as stored, with its id. A second open request between the same two users is
     * refused by the store with a 409, whichever of them sent it.
     */
    FriendRequest save(FriendRequest request);
}
