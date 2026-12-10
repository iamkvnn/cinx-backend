package com.cinx.user.friend.domain;

import java.time.LocalDateTime;

/** The last friendship of a page: the next page starts after it (newest first, then by the pair's ids). */
public record FriendshipCursor(LocalDateTime createdAt, String userLow, String userHigh) {
    public static FriendshipCursor after(Friendship friendship) {
        return new FriendshipCursor(friendship.createdAt(), friendship.userLow(), friendship.userHigh());
    }
}
