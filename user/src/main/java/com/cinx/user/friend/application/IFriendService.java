package com.cinx.user.friend.application;

import com.cinx.user.friend.application.query.FriendPage;
import com.cinx.user.friend.application.query.FriendRelation;
import com.cinx.user.friend.application.query.FriendRequestView;
import com.cinx.user.friend.application.query.SentFriendRequest;

import java.util.List;
import java.util.Map;

/** Mutual friendships between users. Every method acts as {@code me}, the token's subject. */
public interface IFriendService {
    FriendPage friends(String me, String cursor, int limit);

    /** Open requests, {@code incoming} to me or {@code outgoing} from me. */
    List<FriendRequestView> requests(String me, boolean incoming);

    SentFriendRequest send(String me, String userId);

    void accept(String me, String requestId);

    void decline(String me, String requestId);

    void cancel(String me, String requestId);

    void unfriend(String me, String userId);

    /** My relation to each of at most 50 users, in the order asked. */
    Map<String, FriendRelation> relations(String me, List<String> userIds);

    /** Every friend of a user, for the campus service. */
    List<String> friendIdsOf(String userId);
}
