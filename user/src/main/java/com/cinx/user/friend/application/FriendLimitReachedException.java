package com.cinx.user.friend.application;

import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.user.friend.domain.FriendRules;

/** One of the two users already has the maximum of friends; the friend API answers 409 with code FRIEND_LIMIT. */
public class FriendLimitReachedException extends ConflictException {
    public static final String CODE = "FRIEND_LIMIT";

    public FriendLimitReachedException() {
        super(ErrorCode.QUOTA_EXCEEDED, "One of you already has " + FriendRules.MAX_FRIENDS + " friends");
    }
}
