package com.cinx.auth.token.application;

import java.time.Duration;
import java.util.List;

/** What every token this service issues has in common. */
public record TokenSettings(String issuer, List<String> userAudience, Duration accessTtl, Duration serviceTtl) {
    public static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(15);
    public static final Duration DEFAULT_SERVICE_TTL = Duration.ofSeconds(300);

    public TokenSettings(String issuer, List<String> userAudience, Duration accessTtl) {
        this(issuer, userAudience, accessTtl, DEFAULT_SERVICE_TTL);
    }
}
