package com.cinx.user.friend.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/** {@code userId} is the other person: the sender of an incoming request, the recipient of an outgoing one. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record FriendRequestResponse(String id, String userId, String name, String avatarUrl, Instant createdAt) {
}
