package com.cinx.auth.mfa.domain;

import java.time.Instant;
import java.util.List;

public interface RecoveryCodeRepository {
    /** Replaces every code of the account with these hashes. */
    void replaceAll(String accountId, List<String> hashes, Instant now);

    /** Marks the unused code with this hash as used; false when there is none. */
    boolean consume(String accountId, String hash, Instant now);

    void deleteAll(String accountId);
}
