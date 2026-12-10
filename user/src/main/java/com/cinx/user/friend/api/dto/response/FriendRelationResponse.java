package com.cinx.user.friend.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

/** {@code state} is none, friends, outgoing or incoming; {@code requestId} is set for an open request only. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record FriendRelationResponse(String state, String requestId) {
}
