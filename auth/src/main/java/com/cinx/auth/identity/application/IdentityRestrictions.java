package com.cinx.auth.identity.application;

import java.time.Instant;
import java.util.Optional;

/** Lets sign-in honour a ban an admin set through {@link IIdentityService}. */
public interface IdentityRestrictions {
    /** The ban in force for the user now; empty when none. {@code expiresAt} is null for an indefinite ban. */
    Optional<ActiveBan> activeBan(String userId);

    record ActiveBan(Instant expiresAt) {
    }
}
