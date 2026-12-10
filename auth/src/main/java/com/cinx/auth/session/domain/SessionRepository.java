package com.cinx.auth.session.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SessionRepository {
    AuthSession save(AuthSession session);

    Optional<AuthSession> findById(String id);

    /** Loads the session and write-locks it until the transaction ends. */
    Optional<AuthSession> lockById(String id);

    /** Sessions of the account that are not revoked and not idle-expired, most recently used first. */
    List<AuthSession> findActiveByAccount(String accountId, Instant now);
}
