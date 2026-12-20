package com.cinx.gateway.config;

import com.cinx.common.security.AuthorizationChangeKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.WebFilterChainProxy;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The freshness filter inside a real WebFlux security chain, placed as {@link SecurityConfig} places it (right after
 * authentication). The unit test hands the filter its authentication; this one proves the chain does.
 */
class AuthorizationFreshnessChainTest {
    private static final Instant CHANGE = Instant.parse("2026-11-24T10:00:00.500Z");

    private ReactiveValueOperations<String, String> values;
    private WebTestClient client;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        values = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenReturn(Mono.empty());

        // a token named "before" was issued before the change, "after" after it
        ReactiveJwtDecoder decoder = token -> Mono.just(Jwt.withTokenValue(token).header("alg", "RS256").subject("u1")
                .issuedAt(token.equals("before") ? CHANGE.minusSeconds(60) : CHANGE.plusSeconds(60)).build());
        SecurityWebFilterChain chain = ServerHttpSecurity.http()
                .authorizeExchange(exchanges -> exchanges.anyExchange().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtDecoder(decoder)))
                .addFilterAfter(new AuthorizationFreshnessWebFilter(redis, Clock.fixed(CHANGE, ZoneOffset.UTC)),
                        SecurityWebFiltersOrder.AUTHENTICATION)
                .build();
        client = WebTestClient.bindToWebHandler(exchange -> {
                    exchange.getResponse().setStatusCode(HttpStatus.OK);
                    return Mono.empty();
                })
                .webFilter(new WebFilterChainProxy(chain))
                .build();
    }

    @Test
    void aBannedUsersTokenIsRefused() {
        changed("BANNED");

        call("before").expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("TOKEN_AUTHORIZATION_STALE");
    }

    @Test
    @Tag("TC-AUTH-04-01")
    void aTokenIssuedBeforeAReactivationIsRefused() {
        changed("ACTIVE");

        call("before").expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("TOKEN_AUTHORIZATION_STALE");
    }

    @Test
    void aTokenIssuedAfterTheChangePasses() {
        changed("ACTIVE");

        call("after").expectStatus().isOk();
    }

    @Test
    void aUserWithNoChangePasses() {
        call("before").expectStatus().isOk();
    }

    private void changed(String status) {
        when(values.get(AuthorizationChangeKey.key("u1")))
                .thenReturn(Mono.just(AuthorizationChangeKey.encode(status, CHANGE)));
    }

    private WebTestClient.ResponseSpec call(String token) {
        return client.get().uri("/api/v1/orders").headers(h -> h.setBearerAuth(token)).exchange();
    }
}
