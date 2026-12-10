package com.cinx.user.friend.application.query;

/** Where the viewer stands with one other user; {@code requestId} is set for an open request either way. */
public record FriendRelation(State state, String requestId) {
    public static final FriendRelation NONE = new FriendRelation(State.NONE, null);
    public static final FriendRelation FRIENDS = new FriendRelation(State.FRIENDS, null);

    public enum State {
        NONE,
        FRIENDS,
        /** The viewer asked them. */
        OUTGOING,
        /** They asked the viewer. */
        INCOMING
    }
}
