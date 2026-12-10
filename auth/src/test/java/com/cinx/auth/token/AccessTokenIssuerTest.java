package com.cinx.auth.token;

import com.cinx.auth.testsupport.MutableClock;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.IssuedAccessToken;
import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import com.cinx.auth.token.infrastructure.LocalJwtDecoders;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessTokenIssuerTest {
    private static final String ISSUER = "http://localhost:8888";
    private static final Instant T0 = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

    private final SigningKeys keys = FileSigningKeys.load("", "", "", "", true);
    private final MutableClock clock = new MutableClock(T0);
    private final AccessTokenIssuer issuer = new AccessTokenIssuer(keys,
            new TokenSettings(ISSUER, List.of("cinx-api", "cinx-assistant"), Duration.ofMinutes(15)), clock);

    private AccessTokenSpec userSpec() {
        return new AccessTokenSpec("user-1", "web", List.of("cinx-api", "cinx-assistant"), "sid-1",
                List.of("LEARNER"), List.of("notification.read.self"), "an@example.com", "An",
                AccessTokenSpec.ACR_LEVEL_1, List.of("pwd"), T0);
    }

    @Test
    void headerIsAtJwtRs256WithTheKeyId() throws Exception {
        SignedJWT jwt = SignedJWT.parse(issuer.issue(userSpec()).token());
        assertThat(jwt.getHeader().getType().getType()).isEqualTo("at+jwt");
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.getHeader().getKeyID()).isEqualTo(keys.current().getKeyID());
    }

    @Test
    void userTokenCarriesExactlyTheContractClaims() throws Exception {
        IssuedAccessToken issued = issuer.issue(userSpec());
        var claims = SignedJWT.parse(issued.token()).getJWTClaimsSet().getClaims();
        assertThat(claims.keySet()).containsExactlyInAnyOrder("iss", "sub", "aud", "client_id", "iat", "exp", "jti",
                "sid", "roles", "entitlements", "email", "name", "acr", "amr", "auth_time");
        assertThat(claims.get("iss")).isEqualTo(ISSUER);
        assertThat(claims.get("sub")).isEqualTo("user-1");
        assertThat(claims.get("client_id")).isEqualTo("web");
        assertThat(claims.get("sid")).isEqualTo("sid-1");
        assertThat(claims.get("acr")).isEqualTo("urn:cinx:loa:1");
        assertThat(claims.get("amr")).isEqualTo(List.of("pwd"));
        assertThat(claims.get("auth_time")).isEqualTo(T0.getEpochSecond());
        assertThat(claims).doesNotContainKeys("token_kind", "azp", "permissions", "realm_access", "preferred_username");
        assertThat(issued.expiresAt()).isEqualTo(T0.plus(Duration.ofMinutes(15)));
    }

    @Test
    void theSignatureVerifiesWithThePublishedKeyAndTheDecoderAcceptsAUserToken() {
        Jwt jwt = LocalJwtDecoders.user(keys, ISSUER, "cinx-api").decode(issuer.issue(userSpec()).token());
        assertThat(jwt.getSubject()).isEqualTo("user-1");
        assertThat(jwt.getClaimAsStringList("entitlements")).containsExactly("notification.read.self");
    }

    @Test
    void aTamperedTokenIsRejected() {
        String token = issuer.issue(userSpec()).token();
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1])).replace("user-1", "user-2");
        String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes()) + "." + parts[2];
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, ISSUER, "cinx-api").decode(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    void aTokenFromAnotherKeyIsRejected() {
        SigningKeys other = FileSigningKeys.load("", "", "", "", true);
        String token = new AccessTokenIssuer(other, new TokenSettings(ISSUER, List.of("cinx-api"), Duration.ofMinutes(15)), clock)
                .issue(userSpec()).token();
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, ISSUER, "cinx-api").decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void wrongAudienceAndWrongIssuerAreRejected() {
        String token = issuer.issue(userSpec()).token();
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, ISSUER, "cinx-learning-internal").decode(token))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, "http://evil", "cinx-api").decode(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void anExpiredTokenIsRejected() {
        String token = issuer.issue(userSpec()).token();
        JwtDecoder decoder = LocalJwtDecoders.user(keys, ISSUER, "cinx-api");
        assertThat(decoder.decode(token)).isNotNull();
        // the decoder reads the system clock, so issue a token that is already past its lifetime
        MutableClock past = new MutableClock(Instant.now().minus(Duration.ofHours(1)));
        String old = new AccessTokenIssuer(keys, new TokenSettings(ISSUER, List.of("cinx-api"), Duration.ofMinutes(15)), past)
                .issue(userSpec()).token();
        assertThatThrownBy(() -> decoder.decode(old)).isInstanceOf(JwtException.class);
    }

    @Test
    void aUserTokenIsNotAServiceTokenAndTheOtherWayAround() {
        String user = issuer.issue(userSpec()).token();
        JwtDecoder service = LocalJwtDecoders.service(keys, ISSUER, "cinx-api", Set.of());
        assertThatThrownBy(() -> service.decode(user)).isInstanceOf(JwtException.class);

        String serviceToken = issuer.issue(new AccessTokenSpec("cinx-learning-service", "cinx-learning-service",
                List.of("cinx-auth-internal"), null, List.of(), List.of("auth.internal.read"), null, null,
                AccessTokenSpec.ACR_LEVEL_1, List.of("pwd"), T0)).token();
        assertThat(LocalJwtDecoders.service(keys, ISSUER, "cinx-auth-internal", Set.of("cinx-learning-service"))
                .decode(serviceToken).getSubject()).isEqualTo("cinx-learning-service");
        assertThatThrownBy(() -> LocalJwtDecoders.user(keys, ISSUER, "cinx-auth-internal").decode(serviceToken))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void theJwksPublishesNoPrivateKeyMaterial() {
        for (RSAKey key : keys.publicKeys()) {
            assertThat(key.isPrivate()).isFalse();
            assertThat(key.toJSONObject()).doesNotContainKeys("d", "p", "q", "dp", "dq", "qi");
        }
    }

    @Test
    void aTokenSignedByThePreviousKeyStillVerifiesDuringRotation() throws Exception {
        SigningKeys old = FileSigningKeys.load("", "old-kid", "", "", true);
        Path publicPem = Files.createTempFile("auth-prev", ".pem");
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(
                    old.current().toRSAPublicKey().getEncoded());
            Files.writeString(publicPem, "-----BEGIN PUBLIC KEY-----\n" + body + "\n-----END PUBLIC KEY-----\n");
            SigningKeys rotated = FileSigningKeys.load("", "new-kid", publicPem.toString(), "old-kid", true);
            assertThat(rotated.publicKeys()).extracting(JWK::getKeyID).containsExactly("new-kid", "old-kid");

            String token = new AccessTokenIssuer(old, new TokenSettings(ISSUER, List.of("cinx-api"), Duration.ofMinutes(15)),
                    new MutableClock(Instant.now())).issue(userSpec()).token();
            assertThat(LocalJwtDecoders.user(rotated, ISSUER, "cinx-api").decode(token).getSubject()).isEqualTo("user-1");
        } finally {
            Files.deleteIfExists(publicPem);
        }
    }

    @Test
    void withoutAKeyPathOutsideLocalAndTestStartupFails() {
        assertThatThrownBy(() -> FileSigningKeys.load("", "", "", "", false)).isInstanceOf(IllegalStateException.class);
    }
}
