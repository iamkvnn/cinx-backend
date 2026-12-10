package com.cinx.auth.account.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/** A person's sign-in identity: email, optional password, status, the guessing lock and the roles they hold. */
@Getter
@Setter
@Builder(toBuilder = true)
@AllArgsConstructor
public class Account {
    public static final String LEARNER = "LEARNER";
    /** Roles that do not make an account staff; every other role does. */
    private static final Set<String> NON_STAFF_ROLES = Set.of(LEARNER, "INSTRUCTOR");
    /** Misses that start a lock, and again after each further block of this size. */
    static final int MISSES_PER_LOCK = 5;

    private final String id;
    private String email;
    private final String emailNormalized;
    private String displayName;
    private String passwordHash;
    private AccountStatus status;
    private int failedLoginCount;
    private Instant lockedUntil;
    private final Instant createdAt;
    private Instant verifiedAt;
    private Instant updatedAt;
    private Set<String> roles;
    /** The persistence version (optimistic lock); null until first stored. */
    private Long version;

    public static Account register(String id, String email, String emailNormalized, String displayName,
                                   String passwordHash, Instant now) {
        return Account.builder().id(id).email(email).emailNormalized(emailNormalized).displayName(displayName)
                .passwordHash(passwordHash).status(AccountStatus.PENDING_VERIFICATION).createdAt(now).updatedAt(now)
                .roles(new LinkedHashSet<>(Set.of(LEARNER))).build();
    }

    /** A person who proved their email through an external provider: active at once, no password. */
    public static Account registerExternal(String id, String email, String emailNormalized, String displayName, Instant now) {
        Account account = Account.builder().id(id).email(email).emailNormalized(emailNormalized).displayName(displayName)
                .status(AccountStatus.PENDING_VERIFICATION).createdAt(now).updatedAt(now)
                .roles(new LinkedHashSet<>(Set.of(LEARNER))).build();
        account.activate(now);
        return account;
    }

    /**
     * The provider proved the email, so a pending account becomes active. Its password is dropped: whoever registered
     * first never proved the email and must not keep a way in.
     */
    public void verifyByExternalProof(Instant now) {
        if (status != AccountStatus.PENDING_VERIFICATION) return;
        passwordHash = null;
        activate(now);
    }

    /** A second registration of an unverified email replaces the name and password: its first owner never proved it. */
    public void overwritePending(String email, String displayName, String passwordHash, Instant now) {
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.updatedAt = now;
    }

    public void activate(Instant now) {
        status = AccountStatus.ACTIVE;
        verifiedAt = now;
        updatedAt = now;
    }

    public boolean hasPassword() {
        return passwordHash != null;
    }

    public boolean isLocked(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public long lockSecondsLeft(Instant now) {
        return isLocked(now) ? Math.max(1, Duration.between(now, lockedUntil).toSeconds()) : 0;
    }

    /** Counts a wrong password; every fifth miss locks for 1, then 5, then 15 minutes. */
    public void recordFailedLogin(Instant now) {
        failedLoginCount++;
        if (failedLoginCount % MISSES_PER_LOCK == 0) {
            int level = failedLoginCount / MISSES_PER_LOCK;
            lockedUntil = now.plus(Duration.ofMinutes(level == 1 ? 1 : level == 2 ? 5 : 15));
        }
        updatedAt = now;
    }

    public void recordSuccessfulLogin(Instant now) {
        if (failedLoginCount == 0 && lockedUntil == null) return;
        failedLoginCount = 0;
        lockedUntil = null;
        updatedAt = now;
    }

    public void changePassword(String passwordHash, Instant now) {
        this.passwordHash = passwordHash;
        failedLoginCount = 0;
        lockedUntil = null;
        updatedAt = now;
    }

    public boolean isStaff() {
        return roles.stream().anyMatch(role -> !NON_STAFF_ROLES.contains(role));
    }
}
