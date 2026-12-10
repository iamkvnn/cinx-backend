package com.cinx.auth.token.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class FileSigningKeysTest {
    @TempDir
    Path dir;

    private static KeyPair pair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private String encoded(String name, String label, byte[] der) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder().encodeToString(der)
                + "\n-----END " + label + "-----\n");
        return file.toString();
    }

    @Test
    void aStoredKeyIsLoadedWithItsThumbprintAndThePreviousKeyStaysPublished() throws Exception {
        String keyPath = encoded("current", "PRIVATE KEY", pair().getPrivate().getEncoded());
        String previousPath = encoded("previous", "PUBLIC KEY", pair().getPublic().getEncoded());

        FileSigningKeys keys = FileSigningKeys.load(keyPath, "", previousPath, "old-kid", false);

        assertThat(keys.current().getKeyID()).isEqualTo(keys.current().computeThumbprint().toString());
        assertThat(keys.current().isPrivate()).isTrue();
        assertThat(keys.publicKeys()).extracting(key -> key.getKeyID())
                .containsExactly(keys.current().getKeyID(), "old-kid");
        assertThat(keys.publicKeys()).noneMatch(key -> key.isPrivate());
    }

    @Test
    void derivedSecretsDependOnTheKeyAndThePurposeOnly() throws Exception {
        String keyPath = encoded("current", "PRIVATE KEY", pair().getPrivate().getEncoded());
        FileSigningKeys first = FileSigningKeys.load(keyPath, "k", null, null, false);
        FileSigningKeys second = FileSigningKeys.load(keyPath, "k", null, null, false);

        assertThat(first.derive("email-code")).hasSize(32).isEqualTo(second.derive("email-code"))
                .isNotEqualTo(first.derive("other"));
    }

    @Test
    void aMissingKeyIsRefusedOutsideLocalAndTest() {
        TokenConfig config = new TokenConfig();

        assertThatThrownBy(() -> config.signingKeys(new MockEnvironment(), "", "", "", ""))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AUTH_SIGNING_KEY_PATH");
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("local");
        assertThat(config.signingKeys(local, "", "kid", "", "").current().getKeyID()).isEqualTo("kid");
    }

    @Test
    void anUnreadableKeyFileFailsTheLoad() {
        String absent = dir.resolve("absent").toString();

        assertThatThrownBy(() -> FileSigningKeys.load(absent, "", "", "", false))
                .isInstanceOf(IllegalStateException.class).hasMessage("Cannot load the auth signing key");
    }

    @Test
    void tokenSettingsCopyTheConfiguredLifetimesAndAudiences() {
        var settings = new TokenConfig().tokenSettings("http://issuer", List.of("a", "b"), Duration.ofMinutes(1),
                Duration.ofSeconds(30));

        assertThat(settings.issuer()).isEqualTo("http://issuer");
        assertThat(settings.userAudience()).containsExactly("a", "b");
        assertThat(settings.accessTtl()).isEqualTo(Duration.ofMinutes(1));
        assertThat(settings.serviceTtl()).isEqualTo(Duration.ofSeconds(30));
    }
}
