package com.cinx.user.friend.infrastructure.persistence;

import com.cinx.common.exception.ConflictException;
import com.cinx.user.friend.domain.FriendRequest;
import com.cinx.user.friend.domain.FriendRequestStatus;
import com.cinx.user.friend.domain.Friendship;
import com.cinx.user.friend.domain.FriendshipCursor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FriendRepositoryAdaptersTest {
    @Mock FriendRequestJpaRepository requests;
    @Mock FriendshipJpaRepository friendships;
    private final LocalDateTime t = LocalDateTime.of(2026, 4, 5, 6, 7);

    private FriendRequestJpaEntity row(String id, FriendRequestStatus status) {
        FriendRequestJpaEntity e = new FriendRequestJpaEntity();
        e.setId(id);
        e.setFromUserId("a");
        e.setToUserId("b");
        e.setStatus(status);
        e.setCreatedAt(t);
        return e;
    }

    @Test
    void requestFindersMapRowsAndOnlyAskForPending() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        when(requests.findById("r1")).thenReturn(Optional.of(row("r1", FriendRequestStatus.ACCEPTED)));
        when(requests.findFirstByFromUserIdAndToUserIdAndStatus("a", "b", FriendRequestStatus.PENDING))
                .thenReturn(Optional.of(row("r2", FriendRequestStatus.PENDING)));
        when(requests.findByToUserIdAndStatusOrderByCreatedAtDesc("b", FriendRequestStatus.PENDING))
                .thenReturn(List.of(row("r3", FriendRequestStatus.PENDING)));
        when(requests.findByFromUserIdAndStatusOrderByCreatedAtDesc("a", FriendRequestStatus.PENDING))
                .thenReturn(List.of(row("r4", FriendRequestStatus.PENDING)));

        assertThat(adapter.findById("r1")).get().extracting(FriendRequest::getStatus).isEqualTo(FriendRequestStatus.ACCEPTED);
        assertThat(adapter.findPending("a", "b")).get().extracting(FriendRequest::getId).isEqualTo("r2");
        assertThat(adapter.findPendingTo("b")).extracting(FriendRequest::getId).containsExactly("r3");
        assertThat(adapter.findPendingFrom("a")).extracting(FriendRequest::getId).containsExactly("r4");
    }

    @Test
    void pendingBetweenSkipsTheQueryForNoCandidates() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        when(requests.findBetween("a", List.of("b"), FriendRequestStatus.PENDING)).thenReturn(List.of(row("r1", FriendRequestStatus.PENDING)));

        assertThat(adapter.findPendingBetween("a", List.of())).isEmpty();
        verify(requests, never()).findBetween(any(), any(), any());
        assertThat(adapter.findPendingBetween("a", List.of("b"))).hasSize(1);
    }

    @Test
    void declinedAndSentCountsDelegate() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        when(requests.existsByFromUserIdAndToUserIdAndStatusAndRespondedAtAfter("a", "b", FriendRequestStatus.DECLINED, t)).thenReturn(true);
        when(requests.countByFromUserIdAndCreatedAtAfter("a", t)).thenReturn(4L);

        assertThat(adapter.declinedAfter("a", "b", t)).isTrue();
        assertThat(adapter.countSentAfter("a", t)).isEqualTo(4);
    }

    @Test
    void aNewRequestIsFlushedSoADuplicatePendingPairIsAConflict() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        FriendRequest fresh = new FriendRequest(null, "a", "b", FriendRequestStatus.PENDING, t, null);
        when(requests.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("dup"));

        assertThatThrownBy(() -> adapter.save(fresh)).isInstanceOf(ConflictException.class);
    }

    @Test
    void aNewRequestIsInsertedWithItsPendingState() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        when(requests.saveAndFlush(any())).thenAnswer(i -> {
            FriendRequestJpaEntity e = i.getArgument(0);
            e.setId("new-id");
            return e;
        });

        FriendRequest saved = adapter.save(new FriendRequest(null, "a", "b", FriendRequestStatus.PENDING, t, null));

        assertThat(saved.getId()).isEqualTo("new-id");
        assertThat(saved.getFromUserId()).isEqualTo("a");
        assertThat(saved.getStatus()).isEqualTo(FriendRequestStatus.PENDING);
    }

    @Test
    void anExistingRequestOnlyChangesItsStatusAndResponseTime() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        FriendRequestJpaEntity stored = row("r1", FriendRequestStatus.PENDING);
        when(requests.findById("r1")).thenReturn(Optional.of(stored));
        when(requests.save(stored)).thenReturn(stored);

        FriendRequest saved = adapter.save(new FriendRequest("r1", "x", "y", FriendRequestStatus.DECLINED, t, t.plusHours(1)));

        assertThat(saved.getStatus()).isEqualTo(FriendRequestStatus.DECLINED);
        assertThat(saved.getRespondedAt()).isEqualTo(t.plusHours(1));
        assertThat(saved.getFromUserId()).isEqualTo("a");
    }

    @Test
    void savingARequestThatIsGoneFails() {
        FriendRequestRepositoryAdapter adapter = new FriendRequestRepositoryAdapter(requests);
        when(requests.findById("gone")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> adapter.save(new FriendRequest("gone", "a", "b", FriendRequestStatus.CANCELLED, t, t)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void friendshipKeyIsOrderIndependent() {
        FriendshipRepositoryAdapter adapter = new FriendshipRepositoryAdapter(friendships);
        FriendshipJpaEntity.Key key = new FriendshipJpaEntity.Key("a", "b");
        when(friendships.existsById(key)).thenReturn(true);

        assertThat(adapter.exists("b", "a")).isTrue();
        assertThat(adapter.exists("a", "b")).isTrue();
        adapter.delete("b", "a");
        verify(friendships).deleteById(key);
    }

    @Test
    void savedFriendshipStoresTheLowerIdFirst() {
        FriendshipRepositoryAdapter adapter = new FriendshipRepositoryAdapter(friendships);

        adapter.save(Friendship.between("z", "m", t));

        ArgumentCaptor<FriendshipJpaEntity> row = ArgumentCaptor.forClass(FriendshipJpaEntity.class);
        verify(friendships).save(row.capture());
        assertThat(row.getValue().getUserLow()).isEqualTo("m");
        assertThat(row.getValue().getUserHigh()).isEqualTo("z");
        assertThat(row.getValue().getCreatedAt()).isEqualTo(t);
    }

    @Test
    void pageUsesTheFirstPageQueryWithoutACursorAndTheKeysetQueryWithOne() {
        FriendshipRepositoryAdapter adapter = new FriendshipRepositoryAdapter(friendships);
        FriendshipJpaEntity row = new FriendshipJpaEntity("a", "b", t);
        when(friendships.firstPage(eq("a"), any(Pageable.class))).thenReturn(List.of(row));
        when(friendships.pageAfter(eq("a"), eq(t), eq("a"), eq("b"), any(Pageable.class))).thenReturn(List.of());

        assertThat(adapter.page("a", null, 10)).containsExactly(new Friendship("a", "b", t));
        assertThat(adapter.page("a", new FriendshipCursor(t, "a", "b"), 10)).isEmpty();
        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(friendships).firstPage(eq("a"), page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(10);
    }

    @Test
    void friendIdsAreTheOtherSideOfEachPair() {
        FriendshipRepositoryAdapter adapter = new FriendshipRepositoryAdapter(friendships);
        when(friendships.allOf("b")).thenReturn(List.of(new FriendshipJpaEntity("a", "b", t), new FriendshipJpaEntity("b", "c", t)));
        when(friendships.among("b", List.of("a"))).thenReturn(List.of(new FriendshipJpaEntity("a", "b", t)));
        when(friendships.countOf("b")).thenReturn(2L);

        assertThat(adapter.friendIdsOf("b")).containsExactly("a", "c");
        assertThat(adapter.friendsAmong("b", List.of("a"))).containsExactly("a");
        assertThat(adapter.friendsAmong("b", List.of())).isEmpty();
        assertThat(adapter.countOf("b")).isEqualTo(2);
    }
}
