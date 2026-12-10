package com.cinx.commerce.subscription;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The D.2 lab features as the plan sets them, with the keys and value types of contracts/entitlements/cinx-features.yaml. */
class LabEnvironmentProfilesMigrationTest {
    private static String read(String file) throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", file));
    }

    @Test
    void registersTheRootFeatureAndTheTestMachineQuota() throws Exception {
        String sql = read("V22__lab_environment_profiles.sql");

        assertThat(sql).contains("('studio.lab.environment.root', 'learning', 'BOOLEAN', NULL, NULL, 1, 1)");
        assertThat(sql).contains("('studio.lab.test-machine-minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1)");
        String contract = Files.readString(Path.of("..", "contracts", "entitlements", "cinx-features.yaml"));
        assertThat(contract).contains("key: studio.lab.environment.root\n    owner: learning\n    valueType: BOOLEAN");
        assertThat(contract).contains("key: studio.lab.test-machine-minutes\n    owner: learning\n    valueType: QUOTA\n    unit: MINUTE");
    }

    @Test
    void onlyTheStudioPlanGrantsRoot() throws Exception {
        String sql = read("V22__lab_environment_profiles.sql");

        assertThat(sql).contains("('INSTRUCTOR_STUDIO', 'studio.lab.environment.root', 'BOOLEAN', 1,");
        assertThat(sql).contains("('INSTRUCTOR_PRO', 'studio.lab.environment.root', 'BOOLEAN', 0,");
        assertThat(sql).contains("('INSTRUCTOR_FREE', 'studio.lab.environment.root', 'BOOLEAN', 0,");
        assertThat(sql).doesNotContain("'LEARNER_");
    }

    @Test
    void testMachineMinutesFollowThePlanTiers() throws Exception {
        String sql = read("V22__lab_environment_profiles.sql");

        assertThat(sql).contains("('INSTRUCTOR_FREE', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 120, 'MINUTE', 'CALENDAR_MONTH')");
        assertThat(sql).contains("('INSTRUCTOR_PRO', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 1200, 'MINUTE', 'CALENDAR_MONTH')");
        assertThat(sql).contains("('INSTRUCTOR_STUDIO', 'studio.lab.test-machine-minutes', 'QUOTA', NULL, 3000, 'MINUTE', 'CALENDAR_MONTH')");
    }

    @Test
    void theBootstrapFreePlanIsALearnerPlanAndStaysWithoutTheFeatures() throws Exception {
        assertThat(read("R__subscription_bootstrap.sql")).doesNotContain("studio.lab.");
    }
}
