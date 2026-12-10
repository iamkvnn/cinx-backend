package com.cinx.gateway.config;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CinxReactiveJwtDecoderTest {
    private static final String ISSUER = "https://auth.cinx.test";
    private static HttpServer jwks;
    private static KeyPair key;
    private static ReactiveJwtDecoder decoder;

    @BeforeAll
    static void start() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        key = generator.generateKeyPair();
        RSAKey publicJwk = new RSAKey.Builder((RSAPublicKey) key.getPublic()).keyID("k1").build();
        byte[] body = ("{\"keys\":[" + publicJwk.toPublicJWK().toJSONString() + "]}").getBytes(StandardCharsets.UTF_8);
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/jwks", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwks.start();
        decoder = CinxReactiveJwtDecoder.create(ISSUER, "http://127.0.0.1:" + jwks.getAddress().getPort() + "/jwks", "cinx-api");
    }

    @AfterAll
    static void stop() {
        jwks.stop(0);
    }

    @Test
    void acceptsAUserAccessToken() throws Exception {
        assertThat(decoder.decode(token("at+jwt", claims("cinx-api").claim("sid", "s-1"))).block().getSubject())
                .isEqualTo("user-1");
    }

    @Test
    void rejectsAWrongHeaderTypeAudienceAndAServiceToken() throws Exception {
        String plainJwt = token("JWT", claims("cinx-api").claim("sid", "s-1"));
        String otherAudience = token("at+jwt", claims("cinx-commerce-internal").claim("sid", "s-1"));
        String noSession = token("at+jwt", claims("cinx-api"));

        for (String bad : List.of(plainJwt, otherAudience, noSession)) {
            assertThatThrownBy(() -> decoder.decode(bad).block()).isInstanceOf(JwtException.class);
        }
    }

    private static JWTClaimsSet.Builder claims(String audience) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject("user-1").audience(audience)
                .claim("client_id", "web").jwtID("j-1")
                .issueTime(Date.from(now.minusSeconds(1))).expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String token(String type, JWTClaimsSet.Builder claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType(type)).keyID("k1").build(),
                claims.build());
        jwt.sign(new RSASSASigner(key.getPrivate()));
        return jwt.serialize();
    }
}
