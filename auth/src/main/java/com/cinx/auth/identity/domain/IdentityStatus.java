package com.cinx.auth.identity.domain;

/** The account's status as the admin layer and the gateway see it: only ACTIVE may use the platform. */
public enum IdentityStatus {
    ACTIVE,
    BANNED,
    SUSPENDED,
    PENDING_VERIFICATION
}
