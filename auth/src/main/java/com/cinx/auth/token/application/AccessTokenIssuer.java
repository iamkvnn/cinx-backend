package com.cinx.auth.token.application;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/** Signs RFC 9068 access tokens (typ at+jwt, RS256) with the current key. */
@Service
public class AccessTokenIssuer {
    public static final JOSEObjectType TYPE = new JOSEObjectType("at+jwt");

    private final SigningKeys keys;
    private final TokenSettings settings;
    private final Clock clock;

    public AccessTokenIssuer(SigningKeys keys, TokenSettings settings, Clock clock) {
        this.keys = keys;
        this.settings = settings;
        this.clock = clock;
    }

    public IssuedAccessToken issue(AccessTokenSpec spec) {
        return issue(spec, settings.accessTtl());
    }

    /** Service tokens and exchanged tokens use a shorter life than a user's 15 minutes. */
    public IssuedAccessToken issue(AccessTokenSpec spec, java.time.Duration ttl) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        String jti = UUID.randomUUID().toString();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(settings.issuer())
                .subject(spec.subject())
                .audience(spec.audience())
                .claim("client_id", spec.clientId())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt))
                .jwtID(jti)
                .claim("roles", spec.roles())
                .claim("entitlements", spec.entitlements())
                .claim("acr", spec.acr())
                .claim("amr", spec.amr())
                .claim("auth_time", spec.authTime().getEpochSecond());
        if (spec.sessionId() != null) claims.claim("sid", spec.sessionId());
        if (spec.email() != null) claims.claim("email", spec.email());
        if (spec.name() != null) claims.claim("name", spec.name());
        RSAKey key = keys.current();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(TYPE).keyID(key.getKeyID()).build(),
                    claims.build());
            jwt.sign(new RSASSASigner(key));
            return new IssuedAccessToken(jwt.serialize(), expiresAt, jti);
        } catch (JOSEException failure) {
            throw new IllegalStateException("Cannot sign access token", failure);
        }
    }

    public long expiresInSeconds() {
        return settings.accessTtl().toSeconds();
    }

    public java.time.Duration serviceTtl() {
        return settings.serviceTtl();
    }

    public java.util.List<String> userAudience() {
        return settings.userAudience();
    }
}
