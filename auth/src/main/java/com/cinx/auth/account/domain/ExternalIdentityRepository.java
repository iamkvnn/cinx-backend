package com.cinx.auth.account.domain;

import java.time.Instant;
import java.util.Optional;

/** Port: links between an account and a login at an outside provider (for example Google). */
public interface ExternalIdentityRepository {
    Optional<String> findAccountId(String provider, String subject);

    void link(String accountId, String provider, String subject, String email, Instant now);
}
