package com.cinx.user.friend.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** {@code nextCursor} is null on the last page. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record FriendPageResponse(List<FriendResponse> items, String nextCursor) {
}
