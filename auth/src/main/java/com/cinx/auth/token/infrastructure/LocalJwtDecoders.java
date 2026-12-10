package com.cinx.auth.token.infrastructure;

import com.cinx.auth.token.application.SigningKeys;
import com.cinx.common.security.CinxJwtValidators;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Decoders for tokens this service issued, verified with its own public keys instead of a JWKS call to itself. The
 * checks match every other service's decoder: RS256, typ at+jwt, issuer, audience, and the user or service shape.
 */
public final class LocalJwtDecoders {
    private LocalJwtDecoders() {
    }

    public static JwtDecoder user(SigningKeys keys, String issuer, String audience) {
        return create(keys, issuer, audience, CinxJwtValidators.userToken(), Set.of());
    }

    public static JwtDecoder service(SigningKeys keys, String issuer, String audience, Set<String> allowedClients) {
        return create(keys, issuer, audience, CinxJwtValidators.serviceToken(), allowedClients);
    }

    private static JwtDecoder create(SigningKeys keys, String issuer, String audience,
                                     OAuth2TokenValidator<Jwt> shape, Set<String> allowedClients) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(
                new JOSEObjectType(CinxJwtValidators.ACCESS_TOKEN_TYPE)));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256,
                new ImmutableJWKSet<>(new JWKSet(new ArrayList<JWK>(keys.publicKeys())))));
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(JwtValidators.createDefaultWithIssuer(issuer));
        validators.add(new JwtClaimValidator<List<String>>("aud", audiences -> audiences != null && audiences.contains(audience)));
        validators.add(shape);
        if (!allowedClients.isEmpty()) validators.add(CinxJwtValidators.allowedClients(allowedClients));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        return decoder;
    }
}
