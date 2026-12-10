package com.cinx.auth.session.domain;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/** A single-use refresh token, known only by its SHA-256 hash. */
@Getter
@AllArgsConstructor
public class RefreshToken {
    private final String hash;
    private final String sessionId;
    private final Instant issuedAt;
    private Instant usedAt;
    private String replacedBy;

    public static RefreshToken issue(String hash, String sessionId, Instant now) {
        return new RefreshToken(hash, sessionId, now, null, null);
    }

    public boolean isUsed() {
        return usedAt != null;
    }

    public void markUsed(Instant now, String replacedByHash) {
        usedAt = now;
        replacedBy = replacedByHash;
    }
}
