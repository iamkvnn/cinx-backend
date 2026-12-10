package com.cinx.user.friend.application;

import com.cinx.user.friend.domain.FriendRequest;

/** Port: tells notification about friend requests. Delivery is the outbox's job, in the caller's transaction. */
public interface FriendEvents {
    /** user.friend.requested v1, to the recipient. */
    void requested(FriendRequest request, String fromName);

    /** user.friend.accepted v1, to the one who asked. */
    void accepted(FriendRequest request, String accepterName);
}
