package com.cinx.auth.oauth.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.cinx.auth.oauth.application.ClientSecretHasher;
import com.cinx.auth.oauth.application.ServiceClientSecrets;
import com.cinx.auth.oauth.application.SubjectTokenVerifier;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class OAuthConfigTest {
    private final OAuthConfig config = new OAuthConfig();

    @Test
    void theHasherMatchesOnlyTheSecretItHashed() {
        ClientSecretHasher hasher = config.clientSecretHasher();

        String hash = hasher.hash("secret");

        assertThat(hash).startsWith("$argon2id$");
        assertThat(hasher.matches("secret", hash)).isTrue();
        assertThat(hasher.matches("other", hash)).isFalse();
    }

    @Test
    void theSubjectVerifierAcceptsItsOwnUserTokenAndNothingElse() {
        SigningKeys keys = FileSigningKeys.load("", "", "", "", true);
        AccessTokenIssuer issuer = new AccessTokenIssuer(keys,
                new TokenSettings("http://issuer", List.of("cinx-api"), Duration.ofMinutes(15)), Clock.systemUTC());
        String token = issuer.issue(new AccessTokenSpec("a1", "web", List.of("cinx-api"), "s1", List.of("LEARNER"),
                List.of(), "an@example.com", "An", AccessTokenSpec.ACR_LEVEL_1, List.of("pwd"), Instant.now())).token();
        SubjectTokenVerifier verifier = config.subjectTokenVerifier(keys, "http://issuer", "cinx-api");

        assertThat(verifier.verify(token)).get().extracting(jwt -> jwt.getSubject()).isEqualTo("a1");
        assertThat(verifier.verify("not-a-jwt")).isEmpty();
        assertThat(config.subjectTokenVerifier(keys, "http://issuer", "elsewhere").verify(token)).isEmpty();
    }

    @Test
    void startupSyncsTheConfiguredSecretsAndAnEmptyMapWhenNoneAreSet() throws Exception {
        ServiceClientSecrets secrets = mock(ServiceClientSecrets.class);

        config.syncServiceClientSecrets(secrets, new OAuthConfig.ServiceClientProperties(Map.of("c1", "s")))
                .run(new DefaultApplicationArguments());
        config.syncServiceClientSecrets(secrets, new OAuthConfig.ServiceClientProperties(null))
                .run(new DefaultApplicationArguments());

        verify(secrets).sync(Map.of("c1", "s"));
        verify(secrets).sync(Map.of());
    }
}
