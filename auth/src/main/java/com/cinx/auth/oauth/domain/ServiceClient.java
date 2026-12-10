package com.cinx.auth.oauth.domain;

import java.util.Map;
import java.util.Set;

/** A service's identity: its secret hash, the grants it may use, what it may ask for, and the permissions it carries. */
public record ServiceClient(String clientId, String secretHash, Set<String> grantTypes,
                            Map<String, Set<String>> permissionsByAudience, Set<String> exchangeAudiences) {
    public static final String CLIENT_CREDENTIALS = "client_credentials";
    public static final String TOKEN_EXCHANGE = "token-exchange";

    public boolean enabled() {
        return secretHash != null && !secretHash.isBlank();
    }

    public boolean allows(String grantType) {
        return grantTypes.contains(grantType);
    }
}
