package com.cinx.auth.oauth.infrastructure;

import com.cinx.auth.oauth.application.ClientSecretHasher;
import com.cinx.auth.oauth.application.ServiceClientSecrets;
import com.cinx.auth.oauth.application.SubjectTokenVerifier;
import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.infrastructure.LocalJwtDecoders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.util.Map;
import java.util.Optional;

@Configuration
@EnableConfigurationProperties(OAuthConfig.ServiceClientProperties.class)
class OAuthConfig {

    /** client id to its secret, each fed by the variable the service already uses for its own client secret. */
    @ConfigurationProperties("auth.service-clients")
    record ServiceClientProperties(Map<String, String> secrets) {
        Map<String, String> secretsOrEmpty() {
            return secrets == null ? Map.of() : secrets;
        }
    }

    @Bean
    ClientSecretHasher clientSecretHasher() {
        Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
        return new ClientSecretHasher() {
            public String hash(String secret) { return encoder.encode(secret); }
            public boolean matches(String secret, String hash) { return encoder.matches(secret, hash); }
        };
    }

    @Bean
    SubjectTokenVerifier subjectTokenVerifier(SigningKeys keys, @Value("${security.jwt.issuer-uri}") String issuer,
                                              @Value("${security.jwt.audience:cinx-api}") String audience) {
        JwtDecoder decoder = LocalJwtDecoders.user(keys, issuer, audience);
        return token -> {
            try {
                return Optional.of(decoder.decode(token));
            } catch (JwtException invalid) {
                return Optional.empty();
            }
        };
    }

    @Bean
    ApplicationRunner syncServiceClientSecrets(ServiceClientSecrets secrets, ServiceClientProperties properties) {
        return args -> secrets.sync(properties.secretsOrEmpty());
    }
}
