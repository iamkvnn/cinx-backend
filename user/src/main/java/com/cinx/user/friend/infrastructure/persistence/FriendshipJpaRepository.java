package com.cinx.user.friend.infrastructure.persistence;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

interface FriendshipJpaRepository extends JpaRepository<FriendshipJpaEntity, FriendshipJpaEntity.Key> {
    @Query("select count(f) from FriendshipJpaEntity f where f.userLow = :userId or f.userHigh = :userId")
    long countOf(@Param("userId") String userId);

    @Query("""
            select f from FriendshipJpaEntity f
            where f.userLow = :userId or f.userHigh = :userId
            order by f.createdAt desc, f.userLow asc, f.userHigh asc
            """)
    List<FriendshipJpaEntity> firstPage(@Param("userId") String userId, Pageable page);

    @Query("""
            select f from FriendshipJpaEntity f
            where (f.userLow = :userId or f.userHigh = :userId)
              and (f.createdAt < :at
                   or (f.createdAt = :at and (f.userLow > :low or (f.userLow = :low and f.userHigh > :high))))
            order by f.createdAt desc, f.userLow asc, f.userHigh asc
            """)
    List<FriendshipJpaEntity> pageAfter(@Param("userId") String userId, @Param("at") LocalDateTime at,
                                        @Param("low") String low, @Param("high") String high, Pageable page);

    @Query("select f from FriendshipJpaEntity f where f.userLow = :userId or f.userHigh = :userId")
    List<FriendshipJpaEntity> allOf(@Param("userId") String userId);

    @Query("""
            select f from FriendshipJpaEntity f
            where (f.userLow = :userId and f.userHigh in :others) or (f.userHigh = :userId and f.userLow in :others)
            """)
    List<FriendshipJpaEntity> among(@Param("userId") String userId, @Param("others") Collection<String> others);
}
