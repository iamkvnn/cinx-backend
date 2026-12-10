package com.cinx.commerce.subscription;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The ENVIRONMENT lab minutes as the phase D plan sets them, with the key and unit of contracts/entitlements/cinx-features.yaml. */
class LabEnvironmentMinutesMigrationTest {
    private static String read(String file) throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", file));
    }

    @Test
    void registersTheQuotaAndGrantsEachTier() throws Exception {
        String sql = read("V21__lab_environment_minutes.sql");

        assertThat(sql).contains("('learning.lab.environment-minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1)");
        for (String grant : new String[]{"('LEARNER_FREE', 120)", "('INSTRUCTOR_FREE', 120)", "('LEARNER_PLUS', 1200)",
                "('INSTRUCTOR_PRO', 1200)", "('LEARNER_MAX', 3000)", "('INSTRUCTOR_STUDIO', 3000)"}) {
            assertThat(sql).contains(grant);
        }
        assertThat(Files.readString(Path.of("..", "contracts", "entitlements", "cinx-features.yaml")))
                .contains("key: learning.lab.environment-minutes\n    owner: learning\n    valueType: QUOTA\n    unit: MINUTE");
    }

    @Test
    void theBootstrapFreePlanHasTheFreeNumber() throws Exception {
        assertThat(read("R__subscription_bootstrap.sql").replace("\r\n", "\n"))
                .contains("'learning.lab.environment-minutes', 'QUOTA', NULL, 120, 0, 'MINUTE', 'CALENDAR_MONTH')");
    }
}
