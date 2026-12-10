package com.cinx.user.friend.domain;

/** Only PENDING is open; the other three are final. */
public enum FriendRequestStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    CANCELLED
}
