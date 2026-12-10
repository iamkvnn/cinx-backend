package com.cinx.auth.google;

import com.cinx.auth.google.application.GoogleIdentity;
import com.cinx.auth.google.infrastructure.NimbusGoogleIdTokenVerifier;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.testsupport.MutableClock;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NimbusGoogleIdTokenVerifierTest {
    private static final String WEB_CLIENT = "web-client.apps.googleusercontent.com";
    private static RSAKey googleKey;
    private static RSAKey otherKey;
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final NimbusGoogleIdTokenVerifier verifier = new NimbusGoogleIdTokenVerifier(
            new ImmutableJWKSet<>(new JWKSet(googleKey.toPublicJWK())), List.of(WEB_CLIENT, "ios-client"), clock);

    @BeforeAll
    static void keys() throws Exception {
        googleKey = new RSAKeyGenerator(2048).keyID("google-1").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("google-1").generate();
    }

    private String token(RSAKey signer, String issuer, String audience, Instant expires, Object emailVerified) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject("g-123")
                .expirationTime(Date.from(expires)).issueTime(Date.from(clock.instant()))
                .claim("email", "an@example.com").claim("name", "An Nguyen");
        if (emailVerified != null) claims.claim("email_verified", emailVerified);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signer.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(signer));
        return jwt.serialize();
    }

    private String valid() throws Exception {
        return token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().plusSeconds(600), true);
    }

    @Test
    void aValidTokenGivesTheIdentity() throws Exception {
        GoogleIdentity identity = verifier.verify(valid());
        assertThat(identity.subject()).isEqualTo("g-123");
        assertThat(identity.email()).isEqualTo("an@example.com");
        assertThat(identity.name()).isEqualTo("An Nguyen");
        assertThat(identity.emailVerified()).isTrue();
    }

    @Test
    void bothGoogleIssuerSpellingsAreAccepted() throws Exception {
        assertThat(verifier.verify(token(googleKey, "accounts.google.com", "ios-client", clock.instant().plusSeconds(60), true)))
                .isNotNull();
    }

    @Test
    void emailVerifiedFalseOrMissingIsReportedNotTrusted() throws Exception {
        assertThat(verifier.verify(token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().plusSeconds(60), false)).emailVerified()).isFalse();
        assertThat(verifier.verify(token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().plusSeconds(60), null)).emailVerified()).isFalse();
        assertThat(verifier.verify(token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().plusSeconds(60), "true")).emailVerified()).isTrue();
    }

    private void assertInvalid(String token) {
        assertThatThrownBy(() -> verifier.verify(token)).isInstanceOfSatisfying(AuthException.class, e -> {
            assertThat(e.code()).isEqualTo("GOOGLE_TOKEN_INVALID");
            assertThat(e.status().value()).isEqualTo(401);
        });
    }

    @Test
    void aTokenForAnotherClientIdIsRefused() throws Exception {
        assertInvalid(token(googleKey, "https://accounts.google.com", "someone-elses-client", clock.instant().plusSeconds(60), true));
    }

    @Test
    void aWrongIssuerIsRefused() throws Exception {
        assertInvalid(token(googleKey, "https://evil.example.com", WEB_CLIENT, clock.instant().plusSeconds(60), true));
    }

    @Test
    void anExpiredTokenIsRefusedBeyondTheSkew() throws Exception {
        assertInvalid(token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().minus(Duration.ofMinutes(2)), true));
        assertThat(verifier.verify(token(googleKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().minusSeconds(30), true))).isNotNull();
    }

    @Test
    void aTokenSignedByAnotherKeyIsRefused() throws Exception {
        assertInvalid(token(otherKey, "https://accounts.google.com", WEB_CLIENT, clock.instant().plusSeconds(60), true));
    }

    @Test
    void garbageAndUnsignedTokensAreRefused() throws Exception {
        assertInvalid("not-a-jwt");
        String unsigned = new com.nimbusds.jwt.PlainJWT(new JWTClaimsSet.Builder().issuer("https://accounts.google.com")
                .audience(WEB_CLIENT).subject("g").expirationTime(Date.from(clock.instant().plusSeconds(60))).build()).serialize();
        assertInvalid(unsigned);
    }

    @Test
    void withoutConfiguredClientIdsEveryTokenIsRefused() throws Exception {
        NimbusGoogleIdTokenVerifier disabled = new NimbusGoogleIdTokenVerifier(
                new ImmutableJWKSet<>(new JWKSet(googleKey.toPublicJWK())), List.of(), clock);
        assertThatThrownBy(() -> disabled.verify(valid())).isInstanceOfSatisfying(AuthException.class,
                e -> assertThat(e.code()).isEqualTo("GOOGLE_TOKEN_INVALID"));
    }
}
