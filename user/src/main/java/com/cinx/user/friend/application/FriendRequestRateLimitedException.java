package com.cinx.user.friend.application;

import com.cinx.user.friend.domain.FriendRules;

/** The sender has already sent the day's requests; the friend API answers 429. */
public class FriendRequestRateLimitedException extends RuntimeException {
    public FriendRequestRateLimitedException() {
        super("At most " + FriendRules.MAX_REQUESTS_PER_WINDOW + " friend requests in 24 hours");
    }
}
