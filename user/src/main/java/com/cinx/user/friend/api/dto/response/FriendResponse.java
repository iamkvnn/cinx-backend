package com.cinx.user.friend.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record FriendResponse(String userId, String name, String avatarUrl, Instant since) {
}
