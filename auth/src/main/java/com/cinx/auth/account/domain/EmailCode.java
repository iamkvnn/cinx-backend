package com.cinx.auth.account.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;

/** The one live code of an account for a purpose: 6 digits, 10 minutes, 5 tries, then dead. */
@Getter
@Builder
@AllArgsConstructor
public class EmailCode {
    public static final Duration LIFETIME = Duration.ofMinutes(10);
    public static final Duration RESEND_INTERVAL = Duration.ofSeconds(60);
    public static final int MAX_ATTEMPTS = 5;

    public enum Check { OK, WRONG, EXPIRED }

    private final String id;
    private final String accountId;
    private final EmailCodePurpose purpose;
    private String codeHash;
    private Instant expiresAt;
    private int attempts;
    private Instant consumedAt;
    private Instant lastSentAt;
    private final Instant createdAt;

    public static EmailCode issue(String id, String accountId, EmailCodePurpose purpose, String codeHash, Instant now) {
        return new EmailCode(id, accountId, purpose, codeHash, now.plus(LIFETIME), 0, null, now, now);
    }

    /** A new code voids the old one: fresh hash, fresh lifetime, attempts back to zero. */
    public void replace(String codeHash, Instant now) {
        this.codeHash = codeHash;
        expiresAt = now.plus(LIFETIME);
        attempts = 0;
        consumedAt = null;
        lastSentAt = now;
    }

    /** Seconds before another code may be sent, 0 when one may. */
    public long resendWaitSeconds(Instant now) {
        Instant next = lastSentAt.plus(RESEND_INTERVAL);
        return next.isAfter(now) ? Math.max(1, Duration.between(now, next).toSeconds()) : 0;
    }

    public boolean isLive(Instant now) {
        return consumedAt == null && attempts < MAX_ATTEMPTS && expiresAt.isAfter(now);
    }

    public int attemptsLeft() {
        return Math.max(0, MAX_ATTEMPTS - attempts);
    }

    /** Checks a candidate hash; a miss counts as an attempt, a hit consumes the code. */
    public Check check(String candidateHash, Instant now) {
        if (!isLive(now)) return Check.EXPIRED;
        if (MessageDigest.isEqual(codeHash.getBytes(StandardCharsets.UTF_8), candidateHash.getBytes(StandardCharsets.UTF_8))) {
            consumedAt = now;
            return Check.OK;
        }
        attempts++;
        return Check.WRONG;
    }
}
