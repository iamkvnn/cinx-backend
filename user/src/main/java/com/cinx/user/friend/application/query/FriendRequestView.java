package com.cinx.user.friend.application.query;

import java.time.LocalDateTime;

/** An open request seen by one side: {@code userId} is the other person (the sender of an incoming one). */
public record FriendRequestView(String id, String userId, String name, String avatarUrl, LocalDateTime createdAt) {
}
