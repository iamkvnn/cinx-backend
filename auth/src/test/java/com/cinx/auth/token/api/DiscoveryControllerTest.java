package com.cinx.auth.token.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.application.TokenSettings;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiscoveryControllerTest {
    private final SigningKeys keys = FileSigningKeys.load("", "kid-1", "", "", true);
    private final DiscoveryController controller = new DiscoveryController(keys,
            new TokenSettings("http://issuer", List.of("cinx-api"), Duration.ofMinutes(15)));

    @Test
    @SuppressWarnings("unchecked")
    void jwksPublishesOnlyThePublicPartAndIsCacheable() {
        var response = controller.jwks();

        var published = (List<Map<String, Object>>) response.getBody().get("keys");
        assertThat(published).hasSize(1);
        assertThat(published.get(0)).containsEntry("kid", "kid-1").containsKey("n").doesNotContainKey("d");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("max-age=300, public");
    }

    @Test
    void discoveryPointsEveryEndpointAtTheIssuer() {
        assertThat(controller.discovery()).containsEntry("issuer", "http://issuer")
                .containsEntry("jwks_uri", "http://issuer/.well-known/jwks.json")
                .containsEntry("token_endpoint", "http://issuer/oauth/token");
    }
}
