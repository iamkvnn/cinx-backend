package com.cinx.auth.session.domain;

import com.cinx.auth.shared.domain.Client;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One sign-in on one device. It ends by sign-out, revocation, or 30 days without a refresh. */
@Getter
@Setter
@Builder
@AllArgsConstructor
public class AuthSession {
    public static final Duration IDLE_LIFETIME = Duration.ofDays(30);

    private final String id;
    private final String accountId;
    private final Client client;
    private final String deviceName;
    private String acr;
    private List<String> amr;
    private Instant authTime;
    private final Instant createdAt;
    private Instant lastUsedAt;
    private Instant idleExpiresAt;
    private Instant revokedAt;

    public static AuthSession start(String accountId, Client client, String deviceName, String acr, List<String> amr,
                                    Instant now) {
        return AuthSession.builder().id(UUID.randomUUID().toString()).accountId(accountId).client(client)
                .deviceName(deviceName).acr(acr).amr(amr).authTime(now).createdAt(now).lastUsedAt(now)
                .idleExpiresAt(now.plus(IDLE_LIFETIME)).build();
    }

    public boolean isActive(Instant now) {
        return revokedAt == null && idleExpiresAt.isAfter(now);
    }

    /** A refresh happened: the idle clock restarts. */
    public void touch(Instant now) {
        lastUsedAt = now;
        idleExpiresAt = now.plus(IDLE_LIFETIME);
    }

    /** A TOTP code was proved on this session: level 2, with the proof's own time. */
    public void stepUp(Instant now) {
        acr = "urn:cinx:loa:2";
        if (!amr.contains("otp")) {
            java.util.List<String> next = new java.util.ArrayList<>(amr);
            next.add("otp");
            amr = next;
        }
        authTime = now;
    }

    public void revoke(Instant now) {
        if (revokedAt == null) revokedAt = now;
    }
}
