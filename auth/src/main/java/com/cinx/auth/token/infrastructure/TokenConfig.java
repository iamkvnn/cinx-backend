package com.cinx.auth.token.infrastructure;

import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.time.Duration;
import java.util.List;

@Configuration
public class TokenConfig {

    @Bean
    SigningKeys signingKeys(Environment environment,
                            @Value("${auth.signing.key-path:}") String keyPath,
                            @Value("${auth.signing.key-id:}") String keyId,
                            @Value("${auth.signing.previous-public-key-path:}") String previousPath,
                            @Value("${auth.signing.previous-key-id:}") String previousKeyId) {
        return FileSigningKeys.load(keyPath, keyId, previousPath, previousKeyId,
                environment.acceptsProfiles(Profiles.of("local", "test")));
    }

    @Bean
    TokenSettings tokenSettings(@Value("${security.jwt.issuer-uri}") String issuer,
                                @Value("${auth.token.user-audience:cinx-api,cinx-assistant}") List<String> userAudience,
                                @Value("${auth.token.access-ttl:PT15M}") Duration accessTtl,
                                @Value("${auth.token.service-ttl:PT5M}") Duration serviceTtl) {
        return new TokenSettings(issuer, List.copyOf(userAudience), accessTtl, serviceTtl);
    }
}
