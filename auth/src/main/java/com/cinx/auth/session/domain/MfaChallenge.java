package com.cinx.auth.session.domain;

import com.cinx.auth.shared.domain.Client;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

import java.time.Duration;
import java.time.Instant;

/** A sign-in paused for a TOTP code (MFA_REQUIRED) or for enrolling one (MFA_SETUP_REQUIRED). */
@Getter
@AllArgsConstructor
public class MfaChallenge {
    public static final Duration LIFETIME = Duration.ofMinutes(5);
    public static final int MAX_ATTEMPTS = 5;

    public enum Kind { MFA_REQUIRED, MFA_SETUP_REQUIRED }

    private final String hash;
    private final String accountId;
    private final Kind kind;
    private final Client client;
    private final String deviceName;
    /** How the user already proved who they are: pwd or google. It becomes the first amr value. */
    private final String firstFactor;
    @Setter
    private int attempts;
    private final Instant expiresAt;
    @Setter
    private Instant consumedAt;
    private final Instant createdAt;

    public boolean isOpen(Instant now) {
        return consumedAt == null && expiresAt.isAfter(now) && attempts < MAX_ATTEMPTS;
    }

    public static MfaChallenge issue(String hash, String accountId, Kind kind, Client client, String deviceName,
                                     String firstFactor, Instant now) {
        return new MfaChallenge(hash, accountId, kind, client, deviceName, firstFactor, 0, now.plus(LIFETIME), null, now);
    }
}
