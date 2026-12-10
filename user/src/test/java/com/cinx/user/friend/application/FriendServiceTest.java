package com.cinx.user.friend.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.user.friend.application.query.FriendPage;
import com.cinx.user.friend.application.query.FriendRelation;
import com.cinx.user.friend.application.query.FriendRequestView;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The J2 rules on in-memory stores: self, unknown user, duplicates, mutual auto-accept, cooldown, limits, ownership. */
class FriendServiceTest {
    private static final Instant START = Instant.parse("2026-11-10T08:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final InMemoryRequests requests = new InMemoryRequests();
    private final InMemoryFriendships friendships = new InMemoryFriendships();
    private final IUserService users = mock(IUserService.class);
    private final FriendEvents events = mock(FriendEvents.class);
    private FriendService service;

    @BeforeEach
    void setUp() {
        service = new FriendService(requests, friendships, users, events, clock);
        when(users.findByUserId(anyString())).thenAnswer(call -> view(call.getArgument(0)));
        when(users.findByIds(anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            return ids.stream().filter(id -> !id.startsWith("ghost")).map(FriendServiceTest::view).toList();
        });
    }

    @Test
    void askingYourselfIsABadRequest() {
        assertThatThrownBy(() -> service.send("an", "an")).isInstanceOf(BadRequestException.class);
        assertThat(requests.rows).isEmpty();
        verifyNoInteractions(events);
    }

    @Test
    void anUnknownUserIsNotFound() {
        when(users.findByUserId("nobody")).thenThrow(new NotFoundException("User not found"));

        assertThatThrownBy(() -> service.send("an", "nobody")).isInstanceOf(NotFoundException.class);
        assertThat(requests.rows).isEmpty();
    }

    @Test
    void aRequestWaitsAndTellsTheRecipient() {
        SentFriendRequest sent = service.send("an", "binh");

        assertThat(sent.status()).isEqualTo(FriendRequestStatus.PENDING);
        assertThat(requests.byId(sent.id()).isPendingTo("binh")).isTrue();
        verify(events).requested(any(FriendRequest.class), eq("Name of an"));
        assertThat(service.requests("binh", true)).extracting(FriendRequestView::userId, FriendRequestView::name)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("an", "Name of an"));
        assertThat(service.requests("an", false)).extracting(FriendRequestView::userId).containsExactly("binh");
    }

    @Test
    void aSecondRequestToTheSamePersonIsAConflict() {
        service.send("an", "binh");

        assertThatThrownBy(() -> service.send("an", "binh")).isInstanceOf(ConflictException.class);
        assertThat(requests.rows).hasSize(1);
    }

    @Test
    void friendsCannotAskAgain() {
        friendships.save(Friendship.between("an", "binh", now()));

        assertThatThrownBy(() -> service.send("binh", "an")).isInstanceOf(ConflictException.class);
    }

    @Test
    void askingSomeoneWhoAlreadyAskedMakesUsFriends() {
        SentFriendRequest theirs = service.send("binh", "an");

        SentFriendRequest mine = service.send("an", "binh");

        assertThat(mine.status()).isEqualTo(FriendRequestStatus.ACCEPTED);
        assertThat(mine.id()).isEqualTo(theirs.id());
        assertThat(friendships.exists("an", "binh")).isTrue();
        assertThat(requests.rows).hasSize(1);
        assertThat(requests.byId(theirs.id()).getStatus()).isEqualTo(FriendRequestStatus.ACCEPTED);
        verify(events).accepted(any(FriendRequest.class), eq("Name of an"));
        assertThat(service.relations("an", List.of("binh"))).containsEntry("binh", FriendRelation.FRIENDS);
    }

    @Test
    void acceptingMakesFriendsAndTellsTheSender() {
        SentFriendRequest sent = service.send("an", "binh");

        service.accept("binh", sent.id());

        assertThat(friendships.exists("binh", "an")).isTrue();
        assertThat(service.friendIdsOf("an")).containsExactly("binh");
        assertThat(service.friendIdsOf("binh")).containsExactly("an");
        verify(events).accepted(any(FriendRequest.class), eq("Name of binh"));
    }

    @Test
    void onlyTheRecipientMayAcceptOrDeclineAndOnlyTheSenderMayCancel() {
        SentFriendRequest sent = service.send("an", "binh");

        assertThatThrownBy(() -> service.accept("an", sent.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.decline("chi", sent.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.cancel("binh", sent.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.accept("binh", "missing")).isInstanceOf(NotFoundException.class);
        assertThat(requests.byId(sent.id()).isPending()).isTrue();
    }

    @Test
    void aClosedRequestCannotBeAcceptedLater() {
        SentFriendRequest sent = service.send("an", "binh");
        service.cancel("an", sent.id());

        assertThatThrownBy(() -> service.accept("binh", sent.id())).isInstanceOf(NotFoundException.class);
        assertThat(friendships.rows).isEmpty();
        assertThat(service.requests("binh", true)).isEmpty();
    }

    @Test
    void aDeclineIsSilentAndBlocksTheSameRequestFor30Days() {
        SentFriendRequest sent = service.send("an", "binh");
        service.decline("binh", sent.id());
        verify(events, never()).accepted(any(), any());
        assertThat(service.requests("an", false)).isEmpty();
        assertThat(service.relations("an", List.of("binh"))).containsEntry("binh", FriendRelation.NONE);

        clock.advance(Duration.ofDays(29));
        assertThatThrownBy(() -> service.send("an", "binh")).isInstanceOf(ConflictException.class);

        clock.advance(Duration.ofDays(1));
        assertThat(service.send("an", "binh").status()).isEqualTo(FriendRequestStatus.PENDING);
    }

    @Test
    void theDeclinedPersonMayStillBeAskedByTheOneWhoDeclined() {
        SentFriendRequest sent = service.send("an", "binh");
        service.decline("binh", sent.id());

        assertThat(service.send("binh", "an").status()).isEqualTo(FriendRequestStatus.PENDING);
    }

    @Test
    void twentyRequestsADayThen429() {
        for (int i = 0; i < FriendRules.MAX_REQUESTS_PER_WINDOW; i++) {
            SentFriendRequest sent = service.send("an", "u" + i);
            service.cancel("an", sent.id());
        }

        assertThatThrownBy(() -> service.send("an", "late")).isInstanceOf(FriendRequestRateLimitedException.class);

        clock.advance(Duration.ofHours(24));
        assertThat(service.send("an", "late").status()).isEqualTo(FriendRequestStatus.PENDING);
    }

    @Test
    void aFullFriendListOnEitherSideIsFriendLimit() {
        fill("binh", FriendRules.MAX_FRIENDS);

        assertThatThrownBy(() -> service.send("an", "binh")).isInstanceOf(FriendLimitReachedException.class);

        SentFriendRequest fromFull = service.send("an", "chi");
        fill("an", FriendRules.MAX_FRIENDS);
        assertThatThrownBy(() -> service.accept("chi", fromFull.id())).isInstanceOf(FriendLimitReachedException.class);
        assertThat(friendships.exists("an", "chi")).isFalse();
    }

    @Test
    void unfriendIsSilentAndAllowsANewRequest() {
        SentFriendRequest sent = service.send("an", "binh");
        service.accept("binh", sent.id());

        service.unfriend("binh", "an");
        service.unfriend("binh", "an");

        assertThat(friendships.exists("an", "binh")).isFalse();
        assertThat(service.send("an", "binh").status()).isEqualTo(FriendRequestStatus.PENDING);
    }

    @Test
    void relationsTellEachStateWithTheOpenRequest() {
        SentFriendRequest out = service.send("an", "binh");
        SentFriendRequest in = service.send("chi", "an");
        friendships.save(Friendship.between("an", "dung", now()));

        Map<String, FriendRelation> relations = service.relations("an", List.of("binh", "chi", "dung", "em", "binh", " "));

        assertThat(relations.keySet()).containsExactly("binh", "chi", "dung", "em");
        assertThat(relations.get("binh")).isEqualTo(new FriendRelation(FriendRelation.State.OUTGOING, out.id()));
        assertThat(relations.get("chi")).isEqualTo(new FriendRelation(FriendRelation.State.INCOMING, in.id()));
        assertThat(relations.get("dung")).isEqualTo(FriendRelation.FRIENDS);
        assertThat(relations.get("em")).isEqualTo(FriendRelation.NONE);
    }

    @Test
    void relationsAskAboutAtMost50Users() {
        List<String> many = new ArrayList<>();
        for (int i = 0; i <= FriendRules.MAX_RELATION_LOOKUP; i++) {
            many.add("u" + i);
        }

        assertThatThrownBy(() -> service.relations("an", many)).isInstanceOf(BadRequestException.class);
        assertThat(service.relations("an", many.subList(0, FriendRules.MAX_RELATION_LOOKUP))).hasSize(FriendRules.MAX_RELATION_LOOKUP);
    }

    @Test
    void theListPagesNewestFirstWithACursorAndProfiles() {
        for (String friend : List.of("f1", "f2", "f3", "ghost")) {
            friendships.save(Friendship.between("an", friend, now()));
            clock.advance(Duration.ofMinutes(1));
        }

        FriendPage first = service.friends("an", null, 2);
        FriendPage second = service.friends("an", first.nextCursor(), 2);

        assertThat(first.items()).extracting(v -> v.userId()).containsExactly("ghost", "f3");
        assertThat(first.items().get(0).name()).isEmpty();
        assertThat(first.items().get(1).name()).isEqualTo("Name of f3");
        assertThat(first.nextCursor()).isNotBlank();
        assertThat(second.items()).extracting(v -> v.userId()).containsExactly("f2", "f1");
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void aForgedCursorIsABadRequest() {
        assertThatThrownBy(() -> service.friends("an", "not-a-cursor", 10)).isInstanceOf(BadRequestException.class);
    }

    private void fill(String userId, int count) {
        for (int i = 0; i < count; i++) {
            friendships.save(Friendship.between(userId, userId + "-friend-" + i, now()));
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static UserView view(String userId) {
        return new UserView(userId, "Name of " + userId, userId + "@example.com", null, null, null,
                "https://cdn.example.test/" + userId + ".png", null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class InMemoryRequests implements FriendRequestRepository {
        private final Map<String, FriendRequest> rows = new LinkedHashMap<>();

        FriendRequest byId(String id) {
            return rows.get(id);
        }

        @Override
        public Optional<FriendRequest> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<FriendRequest> findPending(String fromUserId, String toUserId) {
            return rows.values().stream().filter(r -> r.isPendingFrom(fromUserId) && r.getToUserId().equals(toUserId)).findFirst();
        }

        @Override
        public List<FriendRequest> findPendingTo(String userId) {
            return rows.values().stream().filter(r -> r.isPendingTo(userId))
                    .sorted(Comparator.comparing(FriendRequest::getCreatedAt).reversed()).toList();
        }

        @Override
        public List<FriendRequest> findPendingFrom(String userId) {
            return rows.values().stream().filter(r -> r.isPendingFrom(userId))
                    .sorted(Comparator.comparing(FriendRequest::getCreatedAt).reversed()).toList();
        }

        @Override
        public List<FriendRequest> findPendingBetween(String userId, Collection<String> others) {
            return rows.values().stream().filter(r -> (r.isPendingFrom(userId) && others.contains(r.getToUserId()))
                    || (r.isPendingTo(userId) && others.contains(r.getFromUserId()))).toList();
        }

        @Override
        public boolean declinedAfter(String fromUserId, String toUserId, LocalDateTime since) {
            return rows.values().stream().anyMatch(r -> r.getFromUserId().equals(fromUserId) && r.getToUserId().equals(toUserId)
                    && r.getStatus() == FriendRequestStatus.DECLINED && r.getRespondedAt().isAfter(since));
        }

        @Override
        public long countSentAfter(String fromUserId, LocalDateTime since) {
            return rows.values().stream().filter(r -> r.getFromUserId().equals(fromUserId) && r.getCreatedAt().isAfter(since)).count();
        }

        @Override
        public FriendRequest save(FriendRequest request) {
            FriendRequest stored = request.getId() != null ? request : new FriendRequest(UUID.randomUUID().toString(),
                    request.getFromUserId(), request.getToUserId(), request.getStatus(), request.getCreatedAt(), request.getRespondedAt());
            rows.put(stored.getId(), stored);
            return stored;
        }
    }

    private static final class InMemoryFriendships implements FriendshipRepository {
        private final List<Friendship> rows = new ArrayList<>();

        @Override
        public boolean exists(String a, String b) {
            Friendship pair = Friendship.between(a, b, null);
            return rows.stream().anyMatch(f -> f.userLow().equals(pair.userLow()) && f.userHigh().equals(pair.userHigh()));
        }

        @Override
        public long countOf(String userId) {
            return rows.stream().filter(f -> f.userLow().equals(userId) || f.userHigh().equals(userId)).count();
        }

        @Override
        public void save(Friendship friendship) {
            rows.add(friendship);
        }

        @Override
        public void delete(String a, String b) {
            Friendship pair = Friendship.between(a, b, null);
            rows.removeIf(f -> f.userLow().equals(pair.userLow()) && f.userHigh().equals(pair.userHigh()));
        }

        @Override
        public List<Friendship> page(String userId, FriendshipCursor after, int limit) {
            Comparator<Friendship> order = Comparator.comparing(Friendship::createdAt).reversed()
                    .thenComparing(Friendship::userLow).thenComparing(Friendship::userHigh);
            List<Friendship> mine = rows.stream().filter(f -> f.userLow().equals(userId) || f.userHigh().equals(userId))
                    .sorted(order).toList();
            int from = 0;
            if (after != null) {
                Friendship last = new Friendship(after.userLow(), after.userHigh(), after.createdAt());
                from = (int) mine.stream().takeWhile(f -> order.compare(f, last) <= 0).count();
            }
            return mine.subList(from, Math.min(mine.size(), from + limit));
        }

        @Override
        public List<String> friendIdsOf(String userId) {
            return rows.stream().filter(f -> f.userLow().equals(userId) || f.userHigh().equals(userId)).map(f -> f.other(userId)).toList();
        }

        @Override
        public List<String> friendsAmong(String userId, Collection<String> others) {
            return friendIdsOf(userId).stream().filter(others::contains).toList();
        }
    }
}
