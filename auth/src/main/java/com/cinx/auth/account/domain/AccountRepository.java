package com.cinx.auth.account.domain;

import java.time.Instant;
import java.util.Optional;

/** Port: where accounts are stored. */
public interface AccountRepository {
    Optional<Account> findById(String id);

    Optional<Account> findByEmailNormalized(String emailNormalized);

    /** Loads the account and holds a write lock until the surrounding transaction ends. */
    Optional<Account> lockByEmailNormalized(String emailNormalized);

    Optional<Account> lockById(String id);

    Account save(Account account);

    /** Ids of accounts with this status that hold this role directly. */
    java.util.List<String> findIdsByRoleAndStatus(String role, AccountStatus status);

    /** Removes PENDING_VERIFICATION accounts created before {@code cutoff}; returns how many. */
    int deleteUnverifiedCreatedBefore(Instant cutoff);
}
