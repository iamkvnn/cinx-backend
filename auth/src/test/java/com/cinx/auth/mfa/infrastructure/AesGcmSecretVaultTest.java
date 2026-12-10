package com.cinx.auth.mfa.infrastructure;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmSecretVaultTest {
    private final AesGcmSecretVault vault = AesGcmSecretVault.random();

    @Test
    void roundTripsASecretAndNeverStoresItInTheClear() {
        byte[] secret = "12345678901234567890".getBytes();
        String stored = vault.encrypt(secret);
        assertThat(vault.decrypt(stored)).isEqualTo(secret);
        assertThat(new String(Base64.getDecoder().decode(stored), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain(new String(secret, java.nio.charset.StandardCharsets.ISO_8859_1));
        assertThat(vault.encrypt(secret)).isNotEqualTo(stored);
    }

    @Test
    void anotherKeyCannotDecryptAndATamperedValueIsRefused() {
        String stored = vault.encrypt("12345678901234567890".getBytes());
        assertThatThrownBy(() -> AesGcmSecretVault.random().decrypt(stored)).isInstanceOf(IllegalStateException.class);
        byte[] raw = Base64.getDecoder().decode(stored);
        raw[raw.length - 1] ^= 1;
        assertThatThrownBy(() -> vault.decrypt(Base64.getEncoder().encodeToString(raw))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theKeyMustBeThirtyTwoBase64Bytes() {
        assertThatThrownBy(() -> AesGcmSecretVault.fromBase64(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AesGcmSecretVault.fromBase64("not base64!!")).isInstanceOf(IllegalStateException.class);
        assertThat(AesGcmSecretVault.fromBase64(Base64.getEncoder().encodeToString(new byte[32]))).isNotNull();
    }

    @Test
    void recoveryCodeHashesAreKeyedAndPerAccount() {
        String hash = vault.hash("a1", "AB3DK9MN");
        assertThat(hash).hasSize(64).isEqualTo(vault.hash("a1", "AB3DK9MN"));
        assertThat(vault.hash("a2", "AB3DK9MN")).isNotEqualTo(hash);
        assertThat(AesGcmSecretVault.random().hash("a1", "AB3DK9MN")).isNotEqualTo(hash);
    }
}
