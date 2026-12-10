package com.cinx.gateway.config;

import com.cinx.common.security.CinxJwtValidators;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

/** Reactive twin of {@code CinxJwtDecoderFactory.user}: issuer, audience, {@code typ: at+jwt}, {@code sid}. */
final class CinxReactiveJwtDecoder {
    private CinxReactiveJwtDecoder() {
    }

    static ReactiveJwtDecoder create(String issuer, String jwkSetUri, String audience) {
        if (issuer == null || issuer.isBlank() || jwkSetUri == null || jwkSetUri.isBlank()
                || audience == null || audience.isBlank()) {
            throw new IllegalArgumentException("issuer-uri, jwk-set-uri and audience are required");
        }
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType(CinxJwtValidators.ACCESS_TOKEN_TYPE))))
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<java.util.List<String>>("aud",
                        audiences -> audiences != null && audiences.contains(audience)),
                CinxJwtValidators.userToken()));
        return decoder;
    }
}
