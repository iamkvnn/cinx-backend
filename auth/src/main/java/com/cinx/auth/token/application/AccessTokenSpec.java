package com.cinx.auth.token.application;

import java.time.Instant;
import java.util.List;

/**
 * The claims of one access token. A user token carries {@code sessionId}; a service token has
 * {@code subject == clientId} and none.
 */
public record AccessTokenSpec(String subject, String clientId, List<String> audience, String sessionId,
                              List<String> roles, List<String> entitlements, String email, String name,
                              String acr, List<String> amr, Instant authTime) {
    public static final String ACR_LEVEL_1 = "urn:cinx:loa:1";
    public static final String ACR_LEVEL_2 = "urn:cinx:loa:2";
}
