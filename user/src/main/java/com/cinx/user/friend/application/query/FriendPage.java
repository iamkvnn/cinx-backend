package com.cinx.user.friend.application.query;

import java.util.List;

/** A page of friends; {@code nextCursor} is null on the last page. */
public record FriendPage(List<FriendView> items, String nextCursor) {
}
