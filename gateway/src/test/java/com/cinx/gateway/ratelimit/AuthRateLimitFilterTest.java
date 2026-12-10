package com.cinx.gateway.ratelimit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthRateLimitFilterTest {
    // 150 s into a 600 s window: a refused caller waits 450 s
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T09:02:30Z"), ZoneOffset.UTC);
    private static final String LOGIN = "/api/v1/auth/login";

    private final Map<String, Long> counters = new HashMap<>();
    private final AtomicInteger passed = new AtomicInteger();
    private final GatewayFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };
    private ReactiveStringRedisTemplate redis;
    private AuthRateLimitFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(ReactiveStringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyList())).thenAnswer(call ->
                Flux.just(counters.merge(((List<String>) call.getArgument(1)).get(0), 1L, Long::sum)));
        filter = new AuthRateLimitFilter(redis, 3, 600, false, "test-key", CLOCK);
    }

    @Test
    void anIpIsRefusedAfterItsLimitWithRateLimitedAndRetryAfter() throws Exception {
        for (int i = 0; i < 3; i++) run(post(LOGIN, "203.0.113.7"));
        ServerWebExchange refused = post(LOGIN, "203.0.113.7");
        run(refused);

        assertThat(passed).hasValue(3);
        assertThat(refused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getResponse().getHeaders().getFirst("Retry-After")).isEqualTo("450");
        assertThat(refused.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode body = new ObjectMapper().readTree(((org.springframework.mock.http.server.reactive.MockServerHttpResponse)
                refused.getResponse()).getBodyAsString().block());
        assertThat(body.get("code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("retryAfterSeconds").asInt()).isEqualTo(450);
    }

    @Test
    void everyListedPathSharesOneCounterPerIp() {
        for (String path : AuthRateLimitFilter.PATHS) run(post(path, "203.0.113.7"));

        assertThat(counters).hasSize(1);
        assertThat(counters.values()).containsExactly((long) AuthRateLimitFilter.PATHS.size());
        assertThat(AuthRateLimitFilter.PATHS).containsExactlyInAnyOrder(
                "/api/v1/auth/login", "/api/v1/auth/login/mfa", "/api/v1/auth/register", "/api/v1/auth/verify-email",
                "/api/v1/auth/resend-code", "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset",
                "/api/v1/auth/google");
    }

    @Test
    void ipsAreCountedApartAndTheKeyHoldsNoRawIp() {
        run(post(LOGIN, "203.0.113.7"));
        run(post(LOGIN, "198.51.100.9"));

        assertThat(counters).hasSize(2);
        assertThat(counters.keySet()).allSatisfy(key ->
                assertThat(key).startsWith("rl:auth:").doesNotContain("203.0.113.7").doesNotContain("198.51.100.9"));
    }

    @Test
    void forwardedForIsIgnoredUnlessTrusted() {
        run(forwarded("203.0.113.7", "1.1.1.1"));
        run(forwarded("203.0.113.7", "2.2.2.2"));
        assertThat(counters).hasSize(1);

        AuthRateLimitFilter trusting = new AuthRateLimitFilter(redis, 3, 600, true, "test-key", CLOCK);
        counters.clear();
        trusting.filter(forwarded("203.0.113.7", "1.1.1.1"), chain).block();
        trusting.filter(forwarded("203.0.113.7", "2.2.2.2, 10.0.0.1"), chain).block();
        assertThat(counters).hasSize(2);
    }

    @Test
    void theCounterExpiresAfterTheWindow() {
        run(post(LOGIN, "203.0.113.7"));

        verify(redis).execute(any(RedisScript.class), anyList(), eq(List.of("600000")));
    }

    @Test
    void redisDownLetsTheRequestThrough() {
        when(redis.execute(any(RedisScript.class), anyList(), anyList())).thenReturn(Flux.error(new RedisConnectionFailureException("down")));

        ServerWebExchange exchange = post(LOGIN, "203.0.113.7");
        run(exchange);

        assertThat(passed).hasValue(1);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void otherRoutesAndMethodsAreNotCounted() {
        run(post("/api/v1/auth/refresh", "203.0.113.7"));
        run(post("/api/v1/auth/logout", "203.0.113.7"));
        run(post("/api/v1/auth/sessions", "203.0.113.7"));
        run(MockServerWebExchange.from(MockServerHttpRequest.get(LOGIN).remoteAddress(address("203.0.113.7"))));
        run(post("/api/v1/courses", "203.0.113.7"));

        assertThat(passed).hasValue(5);
        assertThat(counters).isEmpty();
    }

    private void run(ServerWebExchange exchange) {
        filter.filter(exchange, chain).block();
    }

    private static ServerWebExchange post(String path, String ip) {
        return MockServerWebExchange.from(MockServerHttpRequest.post(path).remoteAddress(address(ip)));
    }

    private static ServerWebExchange forwarded(String ip, String forwardedFor) {
        return MockServerWebExchange.from(MockServerHttpRequest.post(LOGIN)
                .remoteAddress(address(ip)).header("X-Forwarded-For", forwardedFor));
    }

    private static InetSocketAddress address(String ip) {
        return new InetSocketAddress(ip, 50000);
    }
}
