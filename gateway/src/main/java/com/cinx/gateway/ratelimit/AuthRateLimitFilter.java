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
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.util.Map;
import java.util.Set;

/**
 * Per-IP limit on the unauthenticated auth endpoints that guess or mail something: one shared counter of
 * 20 requests per 10 minutes. The IP is counted by an HMAC, never stored raw. When Redis fails the request
 * passes: auth's own per-account lock still holds, and sign-in staying up matters more than the limit.
 */
@Component
public class AuthRateLimitFilter extends RedisRateLimitFilter {
    static final Set<String> PATHS = Set.of(
            "/api/v1/auth/login", "/api/v1/auth/login/mfa", "/api/v1/auth/register",
            "/api/v1/auth/verify-email", "/api/v1/auth/resend-code",
            "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset", "/api/v1/auth/google");

    private final int maxRequests;
    private final long windowMs;

    @Autowired
    public AuthRateLimitFilter(ReactiveStringRedisTemplate redis,
                               @Value("${cinx.rate-limit.auth.max-requests:20}") int maxRequests,
                               @Value("${cinx.rate-limit.auth.window-seconds:600}") int windowSeconds,
                               @Value("${cinx.rate-limit.trust-forwarded-for:false}") boolean trustForwardedFor,
                               @Value("${cinx.rate-limit.key:}") String key) {
        this(redis, maxRequests, windowSeconds, trustForwardedFor, key, Clock.systemUTC());
    }

    AuthRateLimitFilter(ReactiveStringRedisTemplate redis, int maxRequests, int windowSeconds,
                        boolean trustForwardedFor, String key, Clock clock) {
        super(redis, trustForwardedFor, key, clock,
                "cinx.rate-limit.key is not set; auth callers are counted with a key made for this instance only");
        this.maxRequests = maxRequests;
        this.windowMs = windowSeconds * 1000L;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 11;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (request.getMethod() != HttpMethod.POST || !PATHS.contains(request.getPath().value())) {
            return chain.filter(exchange);
        }
        long now = clock.millis();
        String counter = "rl:auth:" + hmac(clientIp(request)) + ":" + (now / windowMs);
        // the decision is made first and errors stop there, so the request itself never runs twice
        return count(counter, windowMs)
                .onErrorResume(failure -> {
                    warnAtMostOncePerWindow(now, windowMs, "Auth rate limit skipped: Redis is unavailable", failure);
                    return Mono.just(-1L);
                })
                .flatMap(used -> {
                    if (used < 0 || used <= maxRequests) return chain.filter(exchange);
                    long retryAfter = Math.max(1, (windowMs - now % windowMs + 999) / 1000);
                    exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
                    return GatewayProblemDetailWriter.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                            "Too many attempts", "Too many attempts from this address; try again in " + retryAfter + " seconds",
                            Map.of("retryAfterSeconds", retryAfter));
                });
    }
}
