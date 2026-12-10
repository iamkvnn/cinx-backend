package com.cinx.auth.token.api;

import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import com.nimbusds.jose.jwk.JWKSet;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** The public keys and issuer metadata other services and clients verify tokens with. */
@RestController
public class DiscoveryController {
    private final SigningKeys keys;
    private final TokenSettings settings;

    public DiscoveryController(SigningKeys keys, TokenSettings settings) {
        this.keys = keys;
        this.settings = settings;
    }

    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(new JWKSet(new java.util.ArrayList<com.nimbusds.jose.jwk.JWK>(keys.publicKeys())).toJSONObject(true));
    }

    @GetMapping(value = "/.well-known/openid-configuration", produces = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> discovery() {
        String issuer = settings.issuer();
        return Map.of(
                "issuer", issuer,
                "jwks_uri", issuer + "/.well-known/jwks.json",
                "token_endpoint", issuer + "/oauth/token",
                "id_token_signing_alg_values_supported", List.of("RS256"),
                "subject_types_supported", List.of("public"),
                "response_types_supported", List.of("token"),
                "grant_types_supported", List.of("client_credentials",
                        "urn:ietf:params:oauth:grant-type:token-exchange"));
    }
}
