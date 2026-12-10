package com.cinx.auth.google.infrastructure;

import com.cinx.auth.google.application.GoogleIdTokenVerifier;
import com.cinx.auth.google.application.GoogleIdentity;
import com.cinx.auth.shared.application.AuthException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Verifies Google ID tokens against Google's published keys: RS256 signature, issuer, audience and expiry. */
public class NimbusGoogleIdTokenVerifier implements GoogleIdTokenVerifier {
    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    private static final Duration SKEW = Duration.ofSeconds(60);

    private final Set<String> clientIds;
    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
    private final Clock clock;

    public NimbusGoogleIdTokenVerifier(JWKSource<SecurityContext> keys, List<String> clientIds, Clock clock) {
        this.clientIds = Set.copyOf(clientIds);
        this.clock = clock;
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        // time, issuer and audience are checked below against the injected clock
        processor.setJWTClaimsSetVerifier((claims, context) -> { });
    }

    @Override
    public GoogleIdentity verify(String idToken) {
        if (clientIds.isEmpty()) throw invalid();
        try {
            JWTClaimsSet claims = processor.process(idToken, null);
            Instant now = clock.instant();
            if (claims.getIssuer() == null || !ISSUERS.contains(claims.getIssuer())) throw invalid();
            if (claims.getAudience() == null || claims.getAudience().stream().noneMatch(clientIds::contains)) throw invalid();
            if (claims.getExpirationTime() == null || !claims.getExpirationTime().toInstant().plus(SKEW).isAfter(now)) throw invalid();
            if (claims.getSubject() == null || claims.getSubject().isBlank()) throw invalid();
            String email = claims.getStringClaim("email");
            if (email == null || email.isBlank()) throw invalid();
            return new GoogleIdentity(claims.getSubject(), email, verified(claims.getClaim("email_verified")),
                    claims.getStringClaim("name"));
        } catch (AuthException failure) {
            throw failure;
        } catch (Exception failure) {
            throw invalid();
        }
    }

    private static boolean verified(Object value) {
        return Boolean.TRUE.equals(value) || "true".equals(value);
    }

    private static AuthException invalid() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALID", "The Google sign-in could not be verified");
    }
}
