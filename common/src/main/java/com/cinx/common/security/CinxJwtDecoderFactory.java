package com.cinx.common.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.SecurityContext;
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
 * Builds the servlet resource-server decoders for tokens issued by the Cinx auth service.
 *
 * <p>Keys come from the JWKS URI, which may be an internal address, while {@code iss} is checked
 * against the public issuer. Every decoder requires the {@code at+jwt} header type, the configured
 * audience, and either the user shape ({@code sid}) or the service shape ({@code sub == client_id}).</p>
 */
public final class CinxJwtDecoderFactory {
    private CinxJwtDecoderFactory() {
    }

    /** Decoder for user tokens: issuer, audience, {@code typ} and {@code sid}. */
    public static JwtDecoder user(String issuer, String jwkSetUri, String audience) {
        return build(issuer, jwkSetUri, audience, CinxJwtValidators.userToken(), Set.of());
    }

    /**
     * Decoder for service tokens. An empty allowlist accepts any client; otherwise
     * {@code client_id} must be listed.
     */
    public static JwtDecoder service(String issuer, String jwkSetUri, String audience,
                                     Set<String> allowedClients) {
        return build(issuer, jwkSetUri, audience, CinxJwtValidators.serviceToken(), allowedClients);
    }

    private static JwtDecoder build(String issuer, String jwkSetUri, String audience,
                                    OAuth2TokenValidator<Jwt> shape, Set<String> allowedClients) {
        requireText(issuer, "security.jwt.issuer-uri");
        requireText(jwkSetUri, "security.jwt.jwk-set-uri");
        requireText(audience, "security.jwt.audience");

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier(
                        new DefaultJOSEObjectTypeVerifier<SecurityContext>(
                                new JOSEObjectType(CinxJwtValidators.ACCESS_TOKEN_TYPE))))
                .build();

        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(JwtValidators.createDefaultWithIssuer(issuer));
        validators.add(new JwtClaimValidator<List<String>>("aud",
                audiences -> audiences != null && audiences.contains(audience)));
        validators.add(shape);
        if (!allowedClients.isEmpty()) validators.add(CinxJwtValidators.allowedClients(allowedClients));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        return decoder;
    }

    private static void requireText(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(property + " is required");
        }
    }
}
