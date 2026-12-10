package com.cinx.user.friend.domain;

import java.time.Duration;

/** The limits of contract J2: they keep friend requests from becoming a spam channel. */
public final class FriendRules {
    /** Friends one user may have; a pair is refused when either side is full. */
    public static final int MAX_FRIENDS = 500;
    /** New requests one user may send in {@link #REQUEST_WINDOW}, whatever became of them. */
    public static final int MAX_REQUESTS_PER_WINDOW = 20;
    public static final Duration REQUEST_WINDOW = Duration.ofHours(24);
    /** After a decline, the sender may not ask the same person again for this long. */
    public static final Duration DECLINE_COOLDOWN = Duration.ofDays(30);
    /** User ids one relations lookup may ask about. */
    public static final int MAX_RELATION_LOOKUP = 50;

    private FriendRules() {
    }
}
