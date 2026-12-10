package com.cinx.gateway.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.server.reactive.ServerHttpRequest;
import reactor.core.publisher.Mono;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared parts of the gateway's Redis fixed-window limits: an atomic increment-and-expire script, the client
 * address (optionally from X-Forwarded-For) counted only as an HMAC, and a Redis-failure warning kept to one per window.
 */
abstract class RedisRateLimitFilter implements GlobalFilter, Ordered {
    private static final RedisScript<Long> FIXED_WINDOW = script();

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final Clock clock;
    private final ReactiveStringRedisTemplate redis;
    private final boolean trustForwardedFor;
    private final byte[] key;
    // epoch, not Long.MIN_VALUE: now minus that would overflow and the first warning would never come
    private final AtomicLong lastWarning = new AtomicLong(0);

    RedisRateLimitFilter(ReactiveStringRedisTemplate redis, boolean trustForwardedFor, String key, Clock clock,
                         String missingKeyWarning) {
        this.redis = redis;
        this.trustForwardedFor = trustForwardedFor;
        this.clock = clock;
        if (key == null || key.isBlank()) {
            log.warn(missingKeyWarning);
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.key = random;
        } else {
            this.key = key.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Counts one request against {@code counter}; the key expires after {@code windowMs}. */
    protected Mono<Long> count(String counter, long windowMs) {
        return redis.execute(FIXED_WINDOW, List.of(counter), List.of(String.valueOf(windowMs))).next();
    }

    protected String clientIp(ServerHttpRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) return forwarded.split(",")[0].trim();
        }
        InetSocketAddress remote = request.getRemoteAddress();
        return remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
    }

    protected String hmac(String ip) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(ip.getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is missing from the JVM", e);
        }
    }

    protected void warnAtMostOncePerWindow(long now, long windowMs, String message, Throwable failure) {
        long last = lastWarning.get();
        if (now - last >= windowMs && lastWarning.compareAndSet(last, now)) {
            log.warn("{} ({})", message, failure.toString());
        }
    }

    private static RedisScript<Long> script() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("ratelimit/fixed-window.lua"));
        script.setResultType(Long.class);
        return script;
    }
}
