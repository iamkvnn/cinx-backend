package com.cinx.common.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CinxJwtAuthenticationConverterTest {
    private final CinxJwtAuthenticationConverter converter = new CinxJwtAuthenticationConverter();

    @Test
    void fallsBackToSubjectButDoesNotTreatSingleScopeAsRole() {
        Jwt jwt = jwt(Map.of("sub", "user-1", "scope", "INSTRUCTOR"));

        var authentication = converter.convert(jwt);

        assertThat(authentication.getName()).isEqualTo("user-1");
        assertThat(authentication.getAuthorities())
                .extracting("authority")
                .contains("SCOPE_INSTRUCTOR")
                .doesNotContain("ROLE_INSTRUCTOR");
    }

    @Test
    void mapsRolesAndScopesAndIgnoresUnknownRoles() {
        Jwt jwt = jwt(Map.of(
                "sub", "user-1",
                "scope", "openid courses:write",
                "roles", List.of("INSTRUCTOR", "offline_access")
        ));

        assertThat(converter.convert(jwt).getAuthorities())
                .extracting("authority")
                .contains("ROLE_INSTRUCTOR", "SCOPE_openid", "SCOPE_courses:write")
                .doesNotContain("ROLE_offline_access");
    }

    @Test
    void doesNotDoublePrefixAlreadyNormalizedRoles() {
        Jwt jwt = jwt(Map.of("sub", "user-1", "roles", List.of("ROLE_PLATFORM_ADMIN")));

        assertThat(converter.convert(jwt).getAuthorities())
                .extracting("authority")
                .containsExactly("ROLE_PLATFORM_ADMIN");
    }

    @Test
    void mapsValidEntitlementsAndDeduplicatesClaims() {
        Jwt jwt = jwt(Map.of(
                "sub", "subject",
                "entitlements", List.of("learning.course.create", " ", "ROLE_ADMIN", "learning.course.create"),
                "plan", "PRO"));

        assertThat(converter.convert(jwt).getAuthorities())
                .extracting("authority")
                .containsExactly("PERM_learning.course.create");
    }

    @Test
    void ignoresTheRetiredKeycloakClaims() {
        Jwt jwt = jwt(Map.of(
                "sub", "subject",
                "realm_access", Map.of("roles", List.of("INSTRUCTOR")),
                "resource_access", Map.of("cinx-api", Map.of("roles", List.of("user.profile.read.self"))),
                "permissions", List.of("learning.course.create")));

        assertThat(converter.convert(jwt).getAuthorities()).isEmpty();
    }

    @Test
    void anInternalChainAddsEntitlementsWithoutHumanRoles() {
        var internal = new CinxJwtAuthenticationConverter(Set.of());
        Jwt jwt = jwt(Map.of(
                "sub", "cinx-notification-service",
                "entitlements", List.of("auth.internal.permission-members.read"),
                "roles", List.of("PLATFORM_ADMIN")));

        assertThat(internal.convert(jwt).getAuthorities())
                .extracting("authority")
                .containsExactly("PERM_auth.internal.permission-members.read");
    }

    private Jwt jwt(Map<String, Object> claims) {
        return Jwt.withTokenValue("token")
                .header("alg", "none")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .claims(values -> values.putAll(claims))
                .build();
    }
}
