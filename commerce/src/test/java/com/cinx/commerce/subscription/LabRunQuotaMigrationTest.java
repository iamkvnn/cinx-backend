package com.cinx.commerce.subscription;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The lab-run quota as plan § Decisions sets it, and the same key and unit as contracts/entitlements/cinx-features.yaml. */
class LabRunQuotaMigrationTest {
    private static String read(String file) throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", file));
    }

    @Test
    void registersTheQuotaAndGrantsEachTier() throws Exception {
        String sql = read("V19__lab_run_quota.sql");

        assertThat(sql).contains("('learning.lab.runs', 'learning', 'QUOTA', 'REQUEST', 'CALENDAR_MONTH', 1, 1)");
        for (String grant : new String[]{"('LEARNER_FREE', 300)", "('INSTRUCTOR_FREE', 300)", "('LEARNER_PLUS', 3000)",
                "('INSTRUCTOR_PRO', 3000)", "('LEARNER_MAX', 10000)", "('INSTRUCTOR_STUDIO', 10000)"}) {
            assertThat(sql).contains(grant);
        }
        assertThat(Files.readString(Path.of("..", "contracts", "entitlements", "cinx-features.yaml")))
                .contains("key: learning.lab.runs\n    owner: learning\n    valueType: QUOTA\n    unit: REQUEST");
    }

    @Test
    void theBootstrapFreePlanHasTheFreeNumber() throws Exception {
        assertThat(read("R__subscription_bootstrap.sql").replace("\r\n", "\n"))
                .contains("'learning.lab.runs', 'QUOTA', NULL, 300, 0, 'REQUEST', 'CALENDAR_MONTH')");
    }
}
