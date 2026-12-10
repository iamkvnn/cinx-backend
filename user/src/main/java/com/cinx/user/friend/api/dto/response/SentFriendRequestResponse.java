package com.cinx.user.friend.api.dto.response;

/** {@code status} is PENDING, or ACCEPTED when that user had already asked (then {@code id} is their request). */
public record SentFriendRequestResponse(String id, String status) {
}
