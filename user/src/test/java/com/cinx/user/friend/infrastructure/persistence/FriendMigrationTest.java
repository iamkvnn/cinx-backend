package com.cinx.user.friend.infrastructure.persistence;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** What the adapters rely on in V9 until the schema is checked against a real MySQL (deferred integration). */
class FriendMigrationTest {
    @Test
    void onePendingRequestPerPairAndOneRowPerFriendship() throws Exception {
        String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V9__friends.sql"));

        assertThat(sql).contains("CREATE TABLE IF NOT EXISTS friend_request", "CREATE TABLE IF NOT EXISTS friendship",
                "WHEN status = 'PENDING'", "LEAST(from_user_id, to_user_id)", "GREATEST(from_user_id, to_user_id)",
                "UNIQUE KEY uk_friend_request_pending_pair (pending_pair)", "PRIMARY KEY (user_low, user_high)",
                "version BIGINT NOT NULL", "responded_at DATETIME(6) NULL");
    }
}
