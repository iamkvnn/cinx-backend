package com.cinx.common.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CinxJwtValidatorsTest {
    private static final Instant NOW = Instant.parse("2026-08-01T00:00:00Z");

    @Test
    void aUserTokenNeedsASessionId() {
        assertThat(CinxJwtValidators.userToken().validate(jwt("user-1", Map.of("client_id", "web", "sid", "s-1")))
                .hasErrors()).isFalse();
        assertThat(CinxJwtValidators.userToken().validate(jwt("user-1", Map.of("client_id", "web")))
                .hasErrors()).isTrue();
        assertThat(CinxJwtValidators.userToken().validate(jwt("user-1", Map.of("sid", " ")))
                .hasErrors()).isTrue();
    }

    @Test
    void aServiceTokenIsItsOwnSubjectWithoutASession() {
        Jwt service = jwt("cinx-notification-service", Map.of("client_id", "cinx-notification-service"));

        assertThat(CinxJwtValidators.serviceToken().validate(service).hasErrors()).isFalse();
        assertThat(CinxJwtValidators.serviceToken().validate(
                jwt("user-1", Map.of("client_id", "cinx-notification-service"))).hasErrors()).isTrue();
        assertThat(CinxJwtValidators.serviceToken().validate(
                jwt("cinx-notification-service", Map.of("client_id", "cinx-notification-service", "sid", "s-1")))
                .hasErrors()).isTrue();
        assertThat(CinxJwtValidators.serviceToken().validate(jwt("cinx-notification-service", Map.of()))
                .hasErrors()).isTrue();
    }

    @Test
    void theClientIdMustBeInTheAllowlist() {
        Jwt service = jwt("cinx-notification-service", Map.of("client_id", "cinx-notification-service"));

        assertThat(CinxJwtValidators.allowedClients(Set.of("cinx-notification-service"))
                .validate(service).hasErrors()).isFalse();
        assertThat(CinxJwtValidators.allowedClients(Set.of("cinx-learning-service"))
                .validate(service).hasErrors()).isTrue();
        assertThat(CinxJwtValidators.allowedClients(Set.of("cinx-learning-service"))
                .validate(jwt("x", Map.of("azp", "cinx-learning-service"))).hasErrors()).isTrue();
    }

    private Jwt jwt(String subject, Map<String, Object> claims) {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject(subject)
                .issuedAt(NOW.minusSeconds(10))
                .expiresAt(NOW.plusSeconds(60))
                .claims(values -> values.putAll(claims))
                .build();
    }
}
