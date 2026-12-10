package com.cinx.user.friend.domain;

import java.util.Collection;
import java.util.List;

/** Port: where friendships are stored. Arguments name the two users in any order. */
public interface FriendshipRepository {
    boolean exists(String a, String b);

    long countOf(String userId);

    void save(Friendship friendship);

    void delete(String a, String b);

    /** Up to {@code limit} friendships of the user, newest first, after the cursor (null for the first page). */
    List<Friendship> page(String userId, FriendshipCursor after, int limit);

    /** The ids of every friend of the user. */
    List<String> friendIdsOf(String userId);

    /** Which of the others are friends of the user. */
    List<String> friendsAmong(String userId, Collection<String> others);
}
