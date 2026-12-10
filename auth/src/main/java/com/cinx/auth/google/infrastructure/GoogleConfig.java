package com.cinx.auth.google.infrastructure;

import com.cinx.auth.google.application.GoogleIdTokenVerifier;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.MalformedURLException;
import java.net.URI;
import java.time.Clock;
import java.util.List;

@Configuration
class GoogleConfig {

    /** Google's keys, cached and refreshed by Nimbus; an empty client-id list disables the endpoint. */
    @Bean
    GoogleIdTokenVerifier googleIdTokenVerifier(@Value("${auth.google.jwks-uri:https://www.googleapis.com/oauth2/v3/certs}") String jwksUri,
                                                @Value("${auth.google.client-ids:}") List<String> clientIds, Clock clock)
            throws MalformedURLException {
        List<String> ids = clientIds.stream().map(String::strip).filter(id -> !id.isEmpty()).toList();
        JWKSource<SecurityContext> keys = JWKSourceBuilder.create(URI.create(jwksUri).toURL()).retrying(true).build();
        return new NimbusGoogleIdTokenVerifier(keys, ids, clock);
    }
}
