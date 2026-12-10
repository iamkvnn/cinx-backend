package com.cinx.user.friend.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.user.friend.application.query.FriendPage;
import com.cinx.user.friend.application.query.FriendRelation;
import com.cinx.user.friend.application.query.FriendRequestView;
import com.cinx.user.friend.application.query.FriendView;
import com.cinx.user.friend.application.query.SentFriendRequest;
import com.cinx.user.friend.domain.FriendRequest;
import com.cinx.user.friend.domain.FriendRequestRepository;
import com.cinx.user.friend.domain.FriendRequestStatus;
import com.cinx.user.friend.domain.FriendRules;
import com.cinx.user.friend.domain.Friendship;
import com.cinx.user.friend.domain.FriendshipCursor;
import com.cinx.user.friend.domain.FriendshipRepository;
import com.cinx.user.profile.application.IUserService;
import com.cinx.user.profile.application.query.UserView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Friend requests and friendships (contract J2). A request to someone who already asked me accepts theirs instead;
 * declines and unfriends are silent; names and photos come from the profiles at read time.
 */
@Service
@RequiredArgsConstructor
public class FriendService implements IFriendService {
    private static final int MAX_PAGE = 100;

    private final FriendRequestRepository requests;
    private final FriendshipRepository friendships;
    private final IUserService users;
    private final FriendEvents events;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public FriendPage friends(String me, String cursor, int limit) {
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        List<Friendship> rows = friendships.page(me, decode(cursor), size + 1);
        boolean more = rows.size() > size;
        List<Friendship> shown = more ? rows.subList(0, size) : rows;
        Map<String, UserView> profiles = profilesOf(shown.stream().map(f -> f.other(me)).toList());
        List<FriendView> items = shown.stream().map(f -> {
            UserView profile = profiles.get(f.other(me));
            return new FriendView(f.other(me), nameOf(profile), profile == null ? null : profile.avatarUrl(), f.createdAt());
        }).toList();
        return new FriendPage(items, more ? encode(FriendshipCursor.after(shown.get(shown.size() - 1))) : null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FriendRequestView> requests(String me, boolean incoming) {
        List<FriendRequest> open = incoming ? requests.findPendingTo(me) : requests.findPendingFrom(me);
        Function<FriendRequest, String> other = incoming ? FriendRequest::getFromUserId : FriendRequest::getToUserId;
        Map<String, UserView> profiles = profilesOf(open.stream().map(other).toList());
        return open.stream().map(r -> {
            UserView profile = profiles.get(other.apply(r));
            return new FriendRequestView(r.getId(), other.apply(r), nameOf(profile),
                    profile == null ? null : profile.avatarUrl(), r.getCreatedAt());
        }).toList();
    }

    @Override
    @Transactional
    public SentFriendRequest send(String me, String userId) {
        if (userId == null || userId.isBlank() || userId.equals(me)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "You cannot send a friend request to yourself");
        }
        users.findByUserId(userId);
        LocalDateTime now = now();
        if (friendships.exists(me, userId)) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "You are already friends");
        }
        if (requests.findPending(me, userId).isPresent()) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "A friend request is already pending");
        }
        Optional<FriendRequest> theirs = requests.findPending(userId, me);
        if (theirs.isPresent()) {
            acceptRequest(theirs.get(), me, now);
            return new SentFriendRequest(theirs.get().getId(), FriendRequestStatus.ACCEPTED);
        }
        if (requests.declinedAfter(me, userId, now.minus(FriendRules.DECLINE_COOLDOWN))) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "A friend request cannot be sent to this user yet");
        }
        requireRoom(me, userId);
        if (requests.countSentAfter(me, now.minus(FriendRules.REQUEST_WINDOW)) >= FriendRules.MAX_REQUESTS_PER_WINDOW) {
            throw new FriendRequestRateLimitedException();
        }
        FriendRequest saved = requests.save(FriendRequest.pending(me, userId, now));
        events.requested(saved, displayName(me));
        return new SentFriendRequest(saved.getId(), FriendRequestStatus.PENDING);
    }

    @Override
    @Transactional
    public void accept(String me, String requestId) {
        FriendRequest request = requests.findById(requestId).filter(r -> r.isPendingTo(me)).orElseThrow(this::noRequest);
        acceptRequest(request, me, now());
    }

    @Override
    @Transactional
    public void decline(String me, String requestId) {
        FriendRequest request = requests.findById(requestId).filter(r -> r.isPendingTo(me)).orElseThrow(this::noRequest);
        request.decline(now());
        requests.save(request);
    }

    @Override
    @Transactional
    public void cancel(String me, String requestId) {
        FriendRequest request = requests.findById(requestId).filter(r -> r.isPendingFrom(me)).orElseThrow(this::noRequest);
        request.cancel(now());
        requests.save(request);
    }

    @Override
    @Transactional
    public void unfriend(String me, String userId) {
        if (userId != null && !userId.equals(me)) {
            friendships.delete(me, userId);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, FriendRelation> relations(String me, List<String> userIds) {
        List<String> ids = userIds == null ? List.of()
                : userIds.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).distinct().toList();
        if (ids.size() > FriendRules.MAX_RELATION_LOOKUP) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "At most " + FriendRules.MAX_RELATION_LOOKUP + " user ids");
        }
        Map<String, FriendRelation> relations = new LinkedHashMap<>();
        ids.forEach(id -> relations.put(id, FriendRelation.NONE));
        if (ids.isEmpty()) {
            return relations;
        }
        Set<String> friends = new HashSet<>(friendships.friendsAmong(me, ids));
        for (FriendRequest open : requests.findPendingBetween(me, ids)) {
            boolean mine = open.getFromUserId().equals(me);
            relations.put(mine ? open.getToUserId() : open.getFromUserId(), new FriendRelation(
                    mine ? FriendRelation.State.OUTGOING : FriendRelation.State.INCOMING, open.getId()));
        }
        friends.forEach(id -> relations.put(id, FriendRelation.FRIENDS));
        return relations;
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> friendIdsOf(String userId) {
        return friendships.friendIdsOf(userId);
    }

    private void acceptRequest(FriendRequest request, String accepterId, LocalDateTime now) {
        requireRoom(request.getFromUserId(), request.getToUserId());
        request.accept(now);
        requests.save(request);
        if (!friendships.exists(request.getFromUserId(), request.getToUserId())) {
            friendships.save(Friendship.between(request.getFromUserId(), request.getToUserId(), now));
        }
        events.accepted(request, displayName(accepterId));
    }

    private void requireRoom(String a, String b) {
        if (friendships.countOf(a) >= FriendRules.MAX_FRIENDS || friendships.countOf(b) >= FriendRules.MAX_FRIENDS) {
            throw new FriendLimitReachedException();
        }
    }

    private NotFoundException noRequest() {
        return new NotFoundException("Friend request not found");
    }

    private Map<String, UserView> profilesOf(List<String> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return users.findByIds(userIds.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(UserView::userId, Function.identity(), (a, b) -> a));
    }

    private String displayName(String userId) {
        return nameOf(profilesOf(List.of(userId)).get(userId));
    }

    private static String nameOf(UserView profile) {
        return profile == null || profile.name() == null ? "" : profile.name();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /** The cursor is opaque to clients: base64url of "createdAt|userLow|userHigh". */
    static String encode(FriendshipCursor cursor) {
        String raw = cursor.createdAt() + "|" + cursor.userLow() + "|" + cursor.userHigh();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static FriendshipCursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 3 || parts[1].isEmpty() || parts[2].isEmpty()) {
                throw new IllegalArgumentException("cursor has " + parts.length + " parts");
            }
            return new FriendshipCursor(LocalDateTime.parse(parts[0]), parts[1], parts[2]);
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "Invalid cursor");
        }
    }
}
