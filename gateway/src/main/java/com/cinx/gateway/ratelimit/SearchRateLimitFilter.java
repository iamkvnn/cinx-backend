package com.cinx.gateway.ratelimit;

import com.cinx.gateway.config.GatewayProblemDetailWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.util.Optional;

/**
 * Per-minute limit on the course search, the one anonymous route that costs an embedding per call (P1-01). A guest is
 * counted by an HMAC of their IP, never the IP itself, and a signed-in user by sub; keys live one window. When Redis
 * fails the request passes: search staying up matters more than the limit.
 */
@Component
public class SearchRateLimitFilter extends RedisRateLimitFilter {
    static final String PATH = "/api/v1/recommendations/search";
    private static final long WINDOW_MS = 60_000;

    private final int guestPerMinute;
    private final int userPerMinute;

    @Autowired
    public SearchRateLimitFilter(ReactiveStringRedisTemplate redis,
                                 @Value("${cinx.rate-limit.search.guest-per-minute:30}") int guestPerMinute,
                                 @Value("${cinx.rate-limit.search.user-per-minute:120}") int userPerMinute,
                                 @Value("${cinx.rate-limit.trust-forwarded-for:false}") boolean trustForwardedFor,
                                 @Value("${cinx.rate-limit.key:}") String key) {
        this(redis, guestPerMinute, userPerMinute, trustForwardedFor, key, Clock.systemUTC());
    }

    SearchRateLimitFilter(ReactiveStringRedisTemplate redis, int guestPerMinute, int userPerMinute,
                          boolean trustForwardedFor, String key, Clock clock) {
        // still no raw IP in Redis; but instances no longer share guest counts, so set the key per environment
        super(redis, trustForwardedFor, key, clock,
                "cinx.rate-limit.key is not set; guests are counted with a key made for this instance only");
        this.guestPerMinute = guestPerMinute;
        this.userPerMinute = userPerMinute;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (request.getMethod() != HttpMethod.GET || !PATH.equals(request.getPath().value())) {
            return chain.filter(exchange);
        }
        long now = clock.millis();
        long window = now / WINDOW_MS;
        return exchange.getPrincipal().map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMap(principal -> {
                    String subject = principal.filter(JwtAuthenticationToken.class::isInstance)
                            .map(p -> "u:" + userId((JwtAuthenticationToken) p))
                            .orElseGet(() -> "ip:" + hmac(clientIp(request)));
                    int limit = subject.startsWith("u:") ? userPerMinute : guestPerMinute;
                    String counter = "rl:search:" + subject + ":" + window;
                    // the decision is made first and errors stop there, so the request itself never runs twice
                    return count(counter, WINDOW_MS)
                            .map(used -> new Decision(limit, used))
                            .onErrorResume(failure -> {
                                warnAtMostOncePerWindow(now, WINDOW_MS, "Search rate limit skipped: Redis is unavailable", failure);
                                return Mono.just(new Decision(limit, -1));
                            });
                })
                .flatMap(decision -> {
                    if (decision.used() < 0) return chain.filter(exchange);
                    exchange.getResponse().getHeaders().set("X-RateLimit-Limit", String.valueOf(decision.limit()));
                    exchange.getResponse().getHeaders().set("X-RateLimit-Remaining", String.valueOf(Math.max(0, decision.limit() - decision.used())));
                    if (decision.used() <= decision.limit()) return chain.filter(exchange);
                    long retryAfter = Math.max(1, (WINDOW_MS - now % WINDOW_MS + 999) / 1000);
                    exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
                    return GatewayProblemDetailWriter.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "QUOTA_EXCEEDED",
                            "Too many searches", "Too many searches this minute; try again in " + retryAfter + " seconds");
                });
    }

    private static String userId(JwtAuthenticationToken authentication) {
        return authentication.getToken().getSubject();
    }

    private record Decision(int limit, long used) {
    }
}
