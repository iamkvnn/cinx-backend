package com.cinx.auth.mfa.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.auth.mfa.application.SecretVault;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class MfaConfigTest {
    private final MfaConfig config = new MfaConfig();

    @Test
    void theConfiguredKeyIsUsedSoSecretsSurviveARestart() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        SecretVault first = config.secretVault(new MockEnvironment(), key);
        SecretVault second = config.secretVault(new MockEnvironment(), key);

        assertThat(second.decrypt(first.encrypt(new byte[]{1, 2, 3}))).containsExactly(1, 2, 3);
    }

    @Test
    void aMissingKeyGivesAThrowawayVaultOnlyUnderTest() {
        MockEnvironment test = new MockEnvironment();
        test.setActiveProfiles("test");

        SecretVault vault = config.secretVault(test, " ");

        assertThat(vault.decrypt(vault.encrypt(new byte[]{9}))).containsExactly(9);
        assertThatThrownBy(() -> config.secretVault(new MockEnvironment(), ""))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AUTH_TOTP_KEY is required");
    }
}
