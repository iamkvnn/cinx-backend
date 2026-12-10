package com.cinx.common.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Set;

/**
 * Claim checks for Cinx access tokens. A user token carries {@code sid}; a service token has
 * {@code sub == client_id} and no {@code sid}.
 */
public final class CinxJwtValidators {
    /** The JOSE {@code typ} header of an RFC 9068 access token. */
    public static final String ACCESS_TOKEN_TYPE = "at+jwt";

    private static final OAuth2Error NOT_USER = new OAuth2Error(
            "invalid_token", "Not a user token", null);
    private static final OAuth2Error NOT_SERVICE = new OAuth2Error(
            "invalid_token", "Not a service token", null);
    private static final OAuth2Error INVALID_CLIENT = new OAuth2Error(
            "invalid_token", "Token client is not allowed", null);

    private CinxJwtValidators() {
    }

    public static OAuth2TokenValidator<Jwt> userToken() {
        return jwt -> hasText(jwt.getClaimAsString("sid"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(NOT_USER);
    }

    public static OAuth2TokenValidator<Jwt> serviceToken() {
        return jwt -> {
            String clientId = jwt.getClaimAsString("client_id");
            boolean service = hasText(clientId)
                    && clientId.equals(jwt.getSubject())
                    && !jwt.hasClaim("sid");
            return service ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(NOT_SERVICE);
        };
    }

    public static OAuth2TokenValidator<Jwt> allowedClients(Set<String> allowedClients) {
        Set<String> allowlist = Set.copyOf(allowedClients);
        return jwt -> {
            String clientId = jwt.getClaimAsString("client_id");
            return clientId != null && allowlist.contains(clientId)
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(INVALID_CLIENT);
        };
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
