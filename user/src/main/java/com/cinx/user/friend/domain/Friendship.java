package com.cinx.user.friend.domain;

import java.time.LocalDateTime;

/** Two users who are friends, stored once with the smaller id first, so the pair reads the same from both sides. */
public record Friendship(String userLow, String userHigh, LocalDateTime createdAt) {

    public static Friendship between(String a, String b, LocalDateTime now) {
        return a.compareTo(b) <= 0 ? new Friendship(a, b, now) : new Friendship(b, a, now);
    }

    /** The friend of {@code userId} in this pair. */
    public String other(String userId) {
        return userLow.equals(userId) ? userHigh : userLow;
    }
}
