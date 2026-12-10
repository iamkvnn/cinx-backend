package com.cinx.user.friend.infrastructure.persistence;

import com.cinx.user.friend.domain.Friendship;
import com.cinx.user.friend.domain.FriendshipCursor;
import com.cinx.user.friend.domain.FriendshipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;

@Component
@RequiredArgsConstructor
class FriendshipRepositoryAdapter implements FriendshipRepository {
    private final FriendshipJpaRepository jpa;

    @Override
    public boolean exists(String a, String b) {
        return jpa.existsById(keyOf(a, b));
    }

    @Override
    public long countOf(String userId) {
        return jpa.countOf(userId);
    }

    @Override
    public void save(Friendship friendship) {
        jpa.save(new FriendshipJpaEntity(friendship.userLow(), friendship.userHigh(), friendship.createdAt()));
    }

    @Override
    public void delete(String a, String b) {
        jpa.deleteById(keyOf(a, b));
    }

    @Override
    public List<Friendship> page(String userId, FriendshipCursor after, int limit) {
        PageRequest page = PageRequest.of(0, limit);
        List<FriendshipJpaEntity> rows = after == null ? jpa.firstPage(userId, page)
                : jpa.pageAfter(userId, after.createdAt(), after.userLow(), after.userHigh(), page);
        return rows.stream().map(FriendshipRepositoryAdapter::toDomain).toList();
    }

    @Override
    public List<String> friendIdsOf(String userId) {
        return jpa.allOf(userId).stream().map(row -> toDomain(row).other(userId)).toList();
    }

    @Override
    public List<String> friendsAmong(String userId, Collection<String> others) {
        if (others.isEmpty()) {
            return List.of();
        }
        return jpa.among(userId, others).stream().map(row -> toDomain(row).other(userId)).toList();
    }

    private static FriendshipJpaEntity.Key keyOf(String a, String b) {
        Friendship pair = Friendship.between(a, b, null);
        return new FriendshipJpaEntity.Key(pair.userLow(), pair.userHigh());
    }

    private static Friendship toDomain(FriendshipJpaEntity row) {
        return new Friendship(row.getUserLow(), row.getUserHigh(), row.getCreatedAt());
    }
}
