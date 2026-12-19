package com.cinx.commerce.subscription;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The slot and the plan split of V29 and V30, and the same composition and credit numbers as contracts/entitlements and plans.yaml. */
class CreatorSlotMigrationTest {
    private static String read(String file) throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", file)).replace("\r\n", "\n");
    }

    @Test
    void theCreditPoolAddsUpAndNothingElseIsSummed() throws Exception {
        assertThat(read("V29__feature_composition.sql"))
                .contains("ADD COLUMN composition VARCHAR(20) NULL")
                .contains("SET composition = 'SUM' WHERE feature_key = 'assistant.credits'");
        assertThat(Files.readString(Path.of("..", "contracts", "entitlements", "cinx-features.yaml")).replace("\r\n", "\n"))
                .contains("resetPolicies: [CALENDAR_MONTH, SUBSCRIPTION_PERIOD]\n    # Both plan lines carry credits; a subject with two plans gets the sum, not the larger one.\n    composition: SUM");
    }

    @Test
    void theCreatorLineGetsItsOwnSlotAndAPaidCreatorPlanMovesIntoIt() throws Exception {
        String sql = read("V30__creator_slot_and_plan_split.sql");

        assertThat(sql).contains("UPDATE plan_product_line SET subscription_slot_code = 'CREATOR' WHERE code = 'CREATOR'");
        assertThat(sql).contains("SET c.subscription_slot_code = 'CREATOR'")
                .contains("WHERE c.subscription_slot_code = 'BASE' AND l.code = 'CREATOR'");
    }

    @Test
    void theCreatorPlansHalveTheirCreditsAndEachLineKeepsOnlyItsOwnFeatures() throws Exception {
        String sql = read("V30__creator_slot_and_plan_split.sql");

        assertThat(sql).contains("WHEN 'INSTRUCTOR_PRO' THEN 3000 WHEN 'INSTRUCTOR_STUDIO' THEN 6000");
        assertThat(sql).contains("WHERE l.code = 'LEARNING'").contains("'assistant.course-checks'").contains("'campus.zone.host'");
        assertThat(sql).contains("WHERE l.code = 'CREATOR'").contains("'learning.lab.runs'").contains("'campus.club.create'");
    }
}
