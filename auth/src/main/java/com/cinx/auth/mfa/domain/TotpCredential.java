package com.cinx.auth.mfa.domain;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/** An account's authenticator secret, encrypted; unconfirmed until the first code proves the app has it. */
@Getter
@AllArgsConstructor
public class TotpCredential {
    private final String accountId;
    private final String secretCiphertext;
    private Instant confirmedAt;
    private Long lastUsedStep;
    private final Instant createdAt;

    public static TotpCredential begin(String accountId, String secretCiphertext, Instant now) {
        return new TotpCredential(accountId, secretCiphertext, null, null, now);
    }

    public boolean isConfirmed() {
        return confirmedAt != null;
    }

    public void confirm(Instant now, long step) {
        confirmedAt = now;
        lastUsedStep = step;
    }

    public void used(long step) {
        lastUsedStep = step;
    }
}
