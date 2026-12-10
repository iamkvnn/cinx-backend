package com.cinx.auth.identity.application;

import com.cinx.auth.identity.domain.AuthorizationRole;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizationCatalogContractTest {
    @Test
    void catalogRolesMatchCodeAndSeededPermissions() throws Exception {
        AuthorizationCatalog catalog = new AuthorizationCatalog();
        assertThat(catalog.roles()).containsExactlyInAnyOrder(AuthorizationRole.values());
        assertThat(catalog.policyVersion()).isPositive();
        assertThat(catalog.effectivePermissions(Set.of(AuthorizationRole.LEARNER)))
                .contains("user.profile.read.self", "commerce.order.create.self")
                .allMatch(permission -> !permission.startsWith("ROLE_") && !permission.startsWith("PERM_"));

        // V8 seeds the token's entitlements; it must grant each role exactly what the catalog says
        String v8 = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V8__role_permissions.sql"));
        Map<String, Set<String>> seeded = new HashMap<>();
        Matcher row = Pattern.compile("INSERT INTO role_permission \\(role_code, permission\\) VALUES \\('([^']+)', '([^']+)'\\)")
                .matcher(v8);
        while (row.find()) seeded.computeIfAbsent(row.group(1), k -> new HashSet<>()).add(row.group(2));
        for (AuthorizationRole role : AuthorizationRole.values()) {
            assertThat(seeded.getOrDefault(role.name(), Set.of()))
                    .as("seeded permissions for %s", role)
                    .containsExactlyInAnyOrderElementsOf(catalog.effectivePermissions(Set.of(role)));
        }
        assertThat(seeded.keySet()).allMatch(name -> Arrays.stream(AuthorizationRole.values()).anyMatch(r -> r.name().equals(name)));
    }

    @Test
    void additiveMigrationDoesNotAutoPromoteLegacyAdmin() throws Exception {
        String migration = Files.readString(Path.of("src", "main", "resources", "db", "migration",
                "V3__authorization_foundation.sql"));

        assertThat(migration).contains("CREATE TABLE identity_account_role", "authorization_version")
                .doesNotContain("THEN 'PLATFORM_ADMIN'", "DROP COLUMN role");
    }
}
