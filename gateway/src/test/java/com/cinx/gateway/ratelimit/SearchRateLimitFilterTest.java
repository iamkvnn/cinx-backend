package com.cinx.gateway.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.lang.reflect.Constructor;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SearchRateLimitFilterTest {
    // 20 s into a minute: a refused caller waits 40 s
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-13T09:00:20Z"), ZoneOffset.UTC);

    private final Map<String, Long> counters = new HashMap<>();
    private final AtomicInteger passed = new AtomicInteger();
    private final GatewayFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };
    private ReactiveStringRedisTemplate redis;
    private SearchRateLimitFilter filter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(ReactiveStringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyList())).thenAnswer(call ->
                Flux.just(counters.merge(((List<String>) call.getArgument(1)).get(0), 1L, Long::sum)));
        filter = new SearchRateLimitFilter(redis, 3, 5, false, "test-key", CLOCK);
    }

    @Test
    @Tag("TC-COM-01-03")
    void aGuestGetsTheGuestLimitThen429WithRetryAfter() {
        for (int i = 0; i < 3; i++) run(guest("203.0.113.7"));
        ServerWebExchange refused = guest("203.0.113.7");
        run(refused);

        assertThat(passed).hasValue(3);
        assertThat(refused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(refused.getResponse().getHeaders().getFirst("Retry-After")).isEqualTo("40");
        assertThat(refused.getResponse().getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("0");
    }

    @Test
    void guestsAreCountedApartAndTheKeyHoldsNoRawIp() {
        run(guest("203.0.113.7"));
        run(guest("198.51.100.9"));

        assertThat(counters).hasSize(2);
        assertThat(counters.keySet()).allSatisfy(key -> {
            assertThat(key).startsWith("rl:search:ip:").doesNotContain("203.0.113.7").doesNotContain("198.51.100.9");
        });
    }

    @Test
    @Tag("TC-COM-01-03")
    void aSignedInUserIsCountedBySubWithTheUserLimit() {
        for (int i = 0; i < 6; i++) run(user("u1", "203.0.113.7"));

        assertThat(passed).hasValue(5);
        assertThat(counters.keySet()).singleElement().satisfies(key -> assertThat(key).startsWith("rl:search:u:u1:"));
    }

    @Test
    void forwardedForIsIgnoredUnlessTrusted() {
        run(guestForwarded("203.0.113.7", "1.1.1.1"));
        run(guestForwarded("203.0.113.7", "2.2.2.2"));
        assertThat(counters).hasSize(1);

        SearchRateLimitFilter trusting = new SearchRateLimitFilter(redis, 3, 5, true, "test-key", CLOCK);
        counters.clear();
        trusting.filter(guestForwarded("203.0.113.7", "1.1.1.1"), chain).block();
        trusting.filter(guestForwarded("203.0.113.7", "2.2.2.2, 10.0.0.1"), chain).block();
        assertThat(counters).hasSize(2);
    }

    @Test
    @Tag("TC-COM-01-03")
    void redisDownLetsTheSearchThrough() {
        when(redis.execute(any(RedisScript.class), anyList(), anyList())).thenReturn(Flux.error(new RedisConnectionFailureException("down")));

        ServerWebExchange exchange = guest("203.0.113.7");
        run(exchange);

        assertThat(passed).hasValue(1);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void otherRoutesAreNotCounted() {
        run(MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/courses").remoteAddress(address("203.0.113.7"))));
        run(MockServerWebExchange.from(MockServerHttpRequest.post(SearchRateLimitFilter.PATH).remoteAddress(address("203.0.113.7"))));

        assertThat(passed).hasValue(2);
        assertThat(counters).isEmpty();
    }

    @Test
    @Tag("TC-COM-01-03")
    void theShippedLimitsAreThirtyAGuestAndOneTwentyASignedInUserPerMinute() throws Exception {
        SearchRateLimitFilter shipped = new SearchRateLimitFilter(redis, 30, 120, false, "test-key", CLOCK);
        for (int i = 0; i < 30; i++) shipped.filter(guest("203.0.113.7"), chain).block();
        ServerWebExchange guestRefused = guest("203.0.113.7");
        shipped.filter(guestRefused, chain).block();
        assertThat(guestRefused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(passed).hasValue(30);

        passed.set(0);
        for (int i = 0; i < 120; i++) shipped.filter(user("u2", "203.0.113.8"), chain).block();
        ServerWebExchange userRefused = user("u2", "203.0.113.8");
        shipped.filter(userRefused, chain).block();
        assertThat(userRefused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(passed).hasValue(120);

        // the same numbers as the @Value defaults in the production constructor
        Constructor<SearchRateLimitFilter> production = SearchRateLimitFilter.class.getDeclaredConstructor(
                ReactiveStringRedisTemplate.class, int.class, int.class, boolean.class, String.class);
        Value guestDefault = production.getParameters()[1].getAnnotation(Value.class);
        Value userDefault = production.getParameters()[2].getAnnotation(Value.class);
        assertThat(guestDefault.value()).endsWith(":30}");
        assertThat(userDefault.value()).endsWith(":120}");
    }

    private void run(ServerWebExchange exchange) {
        filter.filter(exchange, chain).block();
    }

    private static ServerWebExchange guest(String ip) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(SearchRateLimitFilter.PATH + "?query=python").remoteAddress(address(ip)));
    }

    private static ServerWebExchange guestForwarded(String ip, String forwardedFor) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(SearchRateLimitFilter.PATH)
                .remoteAddress(address(ip)).header("X-Forwarded-For", forwardedFor));
    }

    private static ServerWebExchange user(String sub, String ip) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject(sub).build();
        return guest(ip).mutate().principal(Mono.just(new JwtAuthenticationToken(jwt))).build();
    }

    private static InetSocketAddress address(String ip) {
        return new InetSocketAddress(ip, 50000);
    }
}
