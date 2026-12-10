package com.cinx.auth.account.application.query;

import com.cinx.auth.account.domain.AccountStatus;

import java.time.Instant;
import java.util.List;

/** An account as sign-in needs it: effective status (a live ban counts), roles, permissions. */
public record AccountView(String id, String email, String displayName, AccountStatus status, Instant banExpiresAt,
                          boolean hasPassword, boolean staff, List<String> roles, List<String> entitlements) {
}
