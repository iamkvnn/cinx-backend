package com.cinx.gateway.route;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("local")
@AutoConfigureWebTestClient
class AuthRouteTest {
    @Autowired
    private RouteDefinitionLocator routes;
    @Autowired
    private WebTestClient client;

    @Test
    void theAuthApiAndDiscoveryGoToAuthAndTheTokenEndpointIsNotRouted() {
        List<RouteDefinition> all = routes.getRouteDefinitions().collectList().block();
        RouteDefinition route = all.stream().filter(r -> r.getId().equals("auth-public-api")).findFirst().orElseThrow();

        assertThat(route.getUri().toString()).isEqualTo("lb://auth");
        assertThat(route.getPredicates()).singleElement().satisfies(p ->
                assertThat(p.getArgs().values()).containsExactly(
                        "/api/v1/auth/**", "/.well-known/jwks.json", "/.well-known/openid-configuration"));
        assertThat(all).extracting(RouteDefinition::getId).doesNotContain("keycloak");
        assertThat(all).flatExtracting(RouteDefinition::getPredicates)
                .flatExtracting(p -> p.getArgs().values())
                .noneMatch(path -> path.contains("/oauth") || path.contains("/realms"));
    }

    @Test
    void sessionsProfileAndPasswordChangeNeedASignedInCaller() {
        client.get().uri("/api/v1/auth/me/security").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/auth/sessions").exchange().expectStatus().isUnauthorized();
        client.delete().uri("/api/v1/auth/sessions/6f1c8f0e-2f55-4c3e-9a76-2a6c4b6a0a11").exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/v1/auth/password/change").exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/v1/auth/step-up").exchange().expectStatus().isUnauthorized();
        client.delete().uri("/api/v1/auth/mfa/totp").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void theTokenEndpointIsNeverReachableThroughTheGateway() {
        int status = client.post().uri("/oauth/token").exchange().returnResult(String.class).getStatus().value();

        assertThat(status).isIn(401, 403);
    }
}
