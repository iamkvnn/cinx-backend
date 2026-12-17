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

        // V8 seeds the token's entitlements and V10 retires the narrow staff roles; replayed in order they must grant
        // each role exactly what the catalog says
        Map<String, Set<String>> seeded = new HashMap<>();
        Pattern insert = Pattern.compile("INSERT INTO role_permission \\(role_code, permission\\) VALUES \\('([^']+)', '([^']+)'\\)");
        Pattern delete = Pattern.compile("DELETE FROM role_permission WHERE role_code IN \\(([^)]*)\\)");
        for (String file : new String[] {"V8__role_permissions.sql", "V13__single_admin_role.sql"}) {
            String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", file));
            Matcher step = Pattern.compile(insert.pattern() + "|" + delete.pattern()).matcher(sql);
            while (step.find()) {
                if (step.group(1) != null) {
                    seeded.computeIfAbsent(step.group(1), k -> new HashSet<>()).add(step.group(2));
                } else {
                    for (String code : step.group(3).split(",")) seeded.remove(code.trim().replace("'", ""));
                }
            }
        }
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
