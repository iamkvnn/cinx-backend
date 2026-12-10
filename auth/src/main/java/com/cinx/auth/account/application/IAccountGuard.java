package com.cinx.auth.account.application;

/** The guessing lock (BR-OA-05) for second-factor checks, which count toward the same misses as passwords. */
public interface IAccountGuard {
    /** Throws 423 ACCOUNT_LOCKED_TEMPORARILY while the account is locked. */
    void requireUnlocked(String accountId);

    /** Counts a wrong code; throws 423 when this miss starts a lock. */
    void recordFailure(String accountId);

    /** Clears the miss count after a correct second factor. */
    void recordSuccess(String accountId);
}
