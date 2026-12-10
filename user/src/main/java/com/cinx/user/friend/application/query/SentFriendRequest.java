package com.cinx.user.friend.application.query;

import com.cinx.user.friend.domain.FriendRequestStatus;

/** The answer to a send: PENDING, or ACCEPTED when the other user had already asked (their request's id). */
public record SentFriendRequest(String id, FriendRequestStatus status) {
}
