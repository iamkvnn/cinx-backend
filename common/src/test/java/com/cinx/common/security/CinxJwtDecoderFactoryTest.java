package com.cinx.common.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CinxJwtDecoderFactoryTest {
    private static HttpServer jwks;
    private static KeyPair signingKey;
    private static KeyPair wrongKey;
    private static String jwksUri;

    @BeforeAll
    static void startJwks() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        signingKey = generator.generateKeyPair();
        wrongKey = generator.generateKeyPair();
        RSAKey publicJwk = new RSAKey.Builder((RSAPublicKey) signingKey.getPublic()).keyID("cinx-test").build();
        byte[] body = ("{\"keys\":[" + publicJwk.toPublicJWK().toJSONString() + "]}")
                .getBytes(StandardCharsets.UTF_8);
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/jwks", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwks.start();
        jwksUri = "http://127.0.0.1:" + jwks.getAddress().getPort() + "/jwks";
    }

    @AfterAll
    static void stopJwks() {
        jwks.stop(0);
    }

    private static final String ISSUER = "https://auth.cinx.test";

    @Test
    void rejectsMissingIssuer() {
        assertThrows(IllegalArgumentException.class,
                () -> CinxJwtDecoderFactory.user(" ", "http://auth/jwks", "cinx-api"));
    }

    @Test
    void rejectsMissingAudience() {
        assertThrows(IllegalArgumentException.class,
                () -> CinxJwtDecoderFactory.user("http://issuer", "http://auth/jwks", ""));
    }

    @Test
    void rejectsMissingJwksUri() {
        assertThrows(IllegalArgumentException.class,
                () -> CinxJwtDecoderFactory.service("http://issuer", " ", "cinx-api", Set.of()));
    }

    @Test
    void userDecoderAcceptsAUserToken() throws Exception {
        var decoder = CinxJwtDecoderFactory.user(ISSUER, jwksUri, "cinx-api");

        assertEquals("user-1", decoder.decode(sign(signingKey, "at+jwt", userClaims("cinx-api"))).getSubject());
    }

    @Test
    void userDecoderRejectsWrongSignatureIssuerAudienceAndExpiry() {
        var decoder = CinxJwtDecoderFactory.user(ISSUER, jwksUri, "cinx-api");

        assertThrows(JwtException.class, () -> decoder.decode(sign(wrongKey, "at+jwt", userClaims("cinx-api"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                userClaims("cinx-api").issuer("https://evil.test"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt", userClaims("another-api"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                userClaims("cinx-api").expirationTime(Date.from(Instant.now().minusSeconds(60))))));
    }

    @Test
    void requiresTheAccessTokenHeaderType() {
        var decoder = CinxJwtDecoderFactory.user(ISSUER, jwksUri, "cinx-api");

        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "JWT", userClaims("cinx-api"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, null, userClaims("cinx-api"))));
    }

    @Test
    void userDecoderRequiresASessionAndRejectsAServiceToken() {
        var decoder = CinxJwtDecoderFactory.user(ISSUER, jwksUri, "cinx-api");

        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                serviceClaims("cinx-api", "cinx-learning-service"))));
    }

    @Test
    void serviceDecoderAcceptsAnAllowedServiceToken() {
        var decoder = CinxJwtDecoderFactory.service(ISSUER, jwksUri, "cinx-user-internal",
                Set.of("cinx-learning-service"));

        assertDoesNotThrow(() -> decoder.decode(sign(signingKey, "at+jwt",
                serviceClaims("cinx-user-internal", "cinx-learning-service"))));
    }

    @Test
    void serviceDecoderRejectsUserTokensOtherClientsAndOtherAudiences() {
        var decoder = CinxJwtDecoderFactory.service(ISSUER, jwksUri, "cinx-user-internal",
                Set.of("cinx-learning-service"));

        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt", userClaims("cinx-user-internal"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                serviceClaims("cinx-user-internal", "cinx-reporting-service"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                serviceClaims("cinx-commerce-internal", "cinx-learning-service"))));
        assertThrows(JwtException.class, () -> decoder.decode(sign(signingKey, "at+jwt",
                serviceClaims("cinx-user-internal", "cinx-learning-service").claim("sid", "s-1"))));
    }

    private static JWTClaimsSet.Builder userClaims(String audience) {
        return base(audience).subject("user-1").claim("client_id", "web").claim("sid", "session-1")
                .claim("roles", List.of("LEARNER"));
    }

    private static JWTClaimsSet.Builder serviceClaims(String audience, String clientId) {
        return base(audience).subject(clientId).claim("client_id", clientId);
    }

    private static JWTClaimsSet.Builder base(String audience) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(List.of(audience))
                .jwtID("jti-1")
                .issueTime(Date.from(now.minusSeconds(1)))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String sign(KeyPair key, String type, JWTClaimsSet.Builder claims) throws Exception {
        JWSHeader.Builder header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("cinx-test");
        if (type != null) header.type(new JOSEObjectType(type));
        SignedJWT jwt = new SignedJWT(header.build(), claims.build());
        jwt.sign(new RSASSASigner(key.getPrivate()));
        return jwt.serialize();
    }
}
