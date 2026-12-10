package com.cinx.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.assertj.core.api.Assertions.assertThat;

class AuthPublicBearerTokenConverterTest {
    private final AuthPublicBearerTokenConverter converter = new AuthPublicBearerTokenConverter();

    @Test
    void anExpiredBearerOnTheSignInFamilyIsNotParsed() {
        for (String path : AuthPublicBearerTokenConverter.IGNORED_PATHS) {
            assertThat(converter.convert(exchange(path)).block()).as(path).isNull();
        }
        assertThat(AuthPublicBearerTokenConverter.IGNORED_PATHS).contains(
                "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/auth/google");
    }

    @Test
    void theBearerIsStillReadWhereASignedInCallerIsExpected() {
        for (String path : new String[] {"/api/v1/auth/sessions", "/api/v1/auth/me/security",
                "/api/v1/auth/password/change", "/api/v1/auth/mfa/totp/setup", "/api/v1/courses"}) {
            assertThat(converter.convert(exchange(path)).block()).as(path).isNotNull();
        }
    }

    private static MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.post(path)
                .header("Authorization", "Bearer expired.token.value"));
    }
}
