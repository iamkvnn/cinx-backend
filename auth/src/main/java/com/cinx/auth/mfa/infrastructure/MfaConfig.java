package com.cinx.auth.mfa.infrastructure;

import com.cinx.auth.mfa.application.SecretVault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration
class MfaConfig {
    private static final Logger LOG = LoggerFactory.getLogger(MfaConfig.class);

    /** AUTH_TOTP_KEY is separate from the signing key, so rotating one never breaks the other. */
    @Bean
    SecretVault secretVault(Environment environment, @Value("${auth.totp.key:}") String key) {
        if (key == null || key.isBlank()) {
            if (environment.acceptsProfiles(Profiles.of("test"))) {
                LOG.warn("No AUTH_TOTP_KEY: using a throwaway in-memory key. Enrolled TOTP secrets stop working on restart.");
                return AesGcmSecretVault.random();
            }
            throw new IllegalStateException("AUTH_TOTP_KEY is required: a base64 string of 32 random bytes "
                    + "(for example `openssl rand -base64 32`). It encrypts TOTP secrets and must stay stable.");
        }
        return AesGcmSecretVault.fromBase64(key);
    }
}
