package com.cinx.user.friend.application.query;

import java.time.LocalDateTime;

/** One friend as the list shows them; {@code since} is when the friendship began (UTC). */
public record FriendView(String userId, String name, String avatarUrl, LocalDateTime since) {
}
