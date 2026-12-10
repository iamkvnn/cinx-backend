package com.cinx.user.friend.api.mapper;

import com.cinx.user.friend.api.dto.response.FriendPageResponse;
import com.cinx.user.friend.api.dto.response.FriendRelationResponse;
import com.cinx.user.friend.api.dto.response.FriendRequestResponse;
import com.cinx.user.friend.api.dto.response.FriendResponse;
import com.cinx.user.friend.api.dto.response.SentFriendRequestResponse;
import com.cinx.user.friend.application.query.FriendPage;
import com.cinx.user.friend.application.query.FriendRelation;
import com.cinx.user.friend.application.query.FriendRequestView;
import com.cinx.user.friend.application.query.SentFriendRequest;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Views to the JSON of contract J2: UTC instants and lower-case relation states. */
public final class FriendResponses {
    private FriendResponses() {
    }

    public static FriendPageResponse page(FriendPage page) {
        return new FriendPageResponse(page.items().stream()
                .map(f -> new FriendResponse(f.userId(), f.name(), f.avatarUrl(), utc(f.since()))).toList(), page.nextCursor());
    }

    public static FriendRequestResponse request(FriendRequestView r) {
        return new FriendRequestResponse(r.id(), r.userId(), r.name(), r.avatarUrl(), utc(r.createdAt()));
    }

    public static SentFriendRequestResponse sent(SentFriendRequest sent) {
        return new SentFriendRequestResponse(sent.id(), sent.status().name());
    }

    public static Map<String, FriendRelationResponse> relations(Map<String, FriendRelation> relations) {
        Map<String, FriendRelationResponse> out = new LinkedHashMap<>();
        relations.forEach((userId, r) -> out.put(userId,
                new FriendRelationResponse(r.state().name().toLowerCase(Locale.ROOT), r.requestId())));
        return out;
    }

    private static Instant utc(LocalDateTime at) {
        return at == null ? null : at.toInstant(ZoneOffset.UTC);
    }
}
