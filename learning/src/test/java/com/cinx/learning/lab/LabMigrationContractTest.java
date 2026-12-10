package com.cinx.learning.lab;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LabMigrationContractTest {
    private static String migration() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V40__lab_lessons.sql"));
    }

    @Test
    void createsEveryLabTable() throws Exception {
        String sql = migration();
        for (String table : new String[]{"lab_lesson", "lab_language", "lab_test_case", "lab_hint", "lab_release",
                "lab_attempt", "lab_workspace", "learning_lab_run_usage", "learning_lab_run_hold"}) {
            assertThat(sql).contains("CREATE TABLE " + table + " (");
        }
    }

    @Test
    void keepsTheRulesTheServicesRelyOn() throws Exception {
        String sql = migration();
        assertThat(sql).contains("UNIQUE KEY uk_lab_release_lesson_number (lesson_id, number)");
        assertThat(sql).contains("UNIQUE KEY uk_lab_attempt_user_idempotency (user_id, idempotency_key)");
        assertThat(sql).contains("mode VARCHAR(20) NOT NULL DEFAULT 'FUNCTION'");
        assertThat(sql).contains("pass_score DECIMAL(4,2) NOT NULL DEFAULT 5.00");
        assertThat(sql).contains("ALTER TABLE course_certificate_conditions ADD COLUMN min_lab_score DOUBLE NOT NULL DEFAULT 5;");
    }

    private static String projects() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V41__lab_projects.sql"));
    }

    @Test
    void v41AddsTheProjectColumnsAndTheFileTable() throws Exception {
        String sql = projects();
        assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN stack_id VARCHAR(40) NULL;");
        assertThat(sql).contains("CREATE TABLE lab_project_file (");
        assertThat(sql).contains("path VARCHAR(400) NOT NULL");
        assertThat(sql).contains("solution_content MEDIUMTEXT NOT NULL");
        assertThat(sql).contains("starter_content MEDIUMTEXT NULL");
        assertThat(sql).contains("UNIQUE KEY uk_lab_project_file_path (lesson_id, path)");
        assertThat(sql).contains("ON DELETE CASCADE");
        assertThat(sql).contains("ALTER TABLE lab_attempt ADD COLUMN files JSON NULL;");
        assertThat(sql).contains("ALTER TABLE lab_workspace ADD COLUMN files JSON NULL;");
    }

    @Test
    void v41OnlyAddsSoPhaseAsDataIsUntouched() throws Exception {
        assertThat(projects()).doesNotContainIgnoringCase("DROP ").doesNotContainIgnoringCase("UPDATE lab").doesNotContainIgnoringCase("DELETE FROM");
    }

    private static String environments() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V42__lab_environments.sql"));
    }

    @Test
    void v42AddsTheEnvironmentColumnsTheStepAndSessionTablesTheGateAndTheMinuteLedger() throws Exception {
        String sql = environments();
        for (String column : new String[]{"environment_id VARCHAR(40) NULL", "setup_script MEDIUMTEXT NULL", "session_minutes INT NULL",
                "preview_port INT NULL", "work_dir VARCHAR(200) NULL"}) {
            assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN " + column + ";");
        }
        for (String table : new String[]{"lab_step", "lab_session", "lab_session_gate", "learning_lab_minute_usage", "learning_lab_minute_hold"}) {
            assertThat(sql).contains("CREATE TABLE " + table + " (");
        }
        assertThat(sql).contains("CONSTRAINT fk_lab_step_lesson FOREIGN KEY (lesson_id) REFERENCES lab_lesson (lesson_id) ON DELETE CASCADE");
        assertThat(sql).contains("KEY idx_lab_session_status_queued (status, queued_at)");
        assertThat(sql).contains("KEY idx_lab_session_user_status (user_id, status)");
        assertThat(sql).contains("INSERT INTO lab_session_gate (id) VALUES (1);");
        assertThat(sql).contains("ALTER TABLE lab_attempt ADD COLUMN session_id VARCHAR(255) NULL;");
        assertThat(sql).contains("session_id VARCHAR(255) NOT NULL,\n  user_id VARCHAR(255) NOT NULL,\n  period_key");
    }

    @Test
    void v42OnlyAddsSoEarlierPhasesDataIsUntouchedAndTheAttemptPurposeStillFits() throws Exception {
        assertThat(environments()).doesNotContainIgnoringCase("DROP ").doesNotContainIgnoringCase("UPDATE lab").doesNotContainIgnoringCase("DELETE FROM");
        // lab_attempt.purpose is VARCHAR(20) and VALIDATE_ENVIRONMENT is 20 characters
        assertThat("VALIDATE_ENVIRONMENT".length()).isEqualTo(20);
        assertThat(Files.readString(Path.of("src", "main", "resources", "db", "migration", "V40__lab_lessons.sql"))).contains("purpose VARCHAR(20) NOT NULL");
    }

    private static String profiles() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V43__lab_environment_profiles.sql"));
    }

    @Test
    void v43AddsTheProfileTheRecipeAndTheReviewColumns() throws Exception {
        String sql = profiles();
        assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN machine_profile VARCHAR(10) NOT NULL DEFAULT 'STANDARD';");
        assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN recipe JSON NULL;");
        assertThat(sql).contains("ALTER TABLE lab_release ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUIRED';");
        for (String column : new String[]{"review_reason VARCHAR(1000) NULL", "reviewed_by VARCHAR(255) NULL", "reviewed_at DATETIME(6) NULL",
                "review_submitted_by VARCHAR(255) NULL", "review_submitted_at DATETIME(6) NULL"}) {
            assertThat(sql).contains("ALTER TABLE lab_release ADD COLUMN " + column + ";");
        }
        assertThat(sql).contains("KEY idx_lab_release_review (review_status, review_submitted_at)");
        // the longest value of each enum fits its column
        assertThat("STANDARD".length()).isLessThanOrEqualTo(10);
        assertThat("PENDING_REVIEW".length()).isLessThanOrEqualTo(20);
    }

    @Test
    void v43KeepsADraftWithASetupScriptOnRootAndNeverDeletesOrDrops() throws Exception {
        String sql = profiles();
        assertThat(sql).contains("UPDATE lab_lesson SET machine_profile = 'ROOT'");
        assertThat(sql).contains("kind = 'ENVIRONMENT' AND setup_script IS NOT NULL AND TRIM(setup_script) <> ''");
        assertThat(sql).doesNotContainIgnoringCase("DROP ").doesNotContainIgnoringCase("DELETE FROM");
        assertThat(sql.indexOf("UPDATE lab_lesson")).isGreaterThan(sql.indexOf("ADD COLUMN machine_profile"));
    }

    @Test
    void v43NeedsNoNewTableBecauseTestMachineMinutesShareTheMinuteLedgerByPeriodKey() throws Exception {
        assertThat(profiles()).doesNotContain("CREATE TABLE");
        assertThat(Files.readString(Path.of("src", "main", "java", "com", "cinx", "learning", "lab", "application", "LabMinuteQuota.java")))
                .contains("\"TM:\"").contains("\"CM:\"");
    }

    private static String phaseE() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V44__lab_tutor_ports_app.sql"));
    }

    @Test
    void v44AddsTheTutorSwitchOnByDefaultAndTheWarningColumn() throws Exception {
        String sql = phaseE();
        assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN tutor_enabled BOOLEAN NOT NULL DEFAULT TRUE;");
        assertThat(sql).contains("ALTER TABLE lab_session ADD COLUMN warned_minutes INT NULL;");
        assertThat(sql).doesNotContain("CREATE TABLE").doesNotContainIgnoringCase("DELETE FROM");
    }

    @Test
    void v44CopiesTheSinglePreviewPortIntoTheListBeforeDroppingIt() throws Exception {
        String sql = phaseE();
        assertThat(sql).contains("ALTER TABLE lab_lesson ADD COLUMN preview_ports JSON NULL;");
        assertThat(sql).contains("JSON_ARRAY(JSON_OBJECT('port', preview_port, 'label', 'Xem trước'))");
        assertThat(sql).contains("WHERE preview_port IS NOT NULL");
        assertThat(sql.indexOf("UPDATE lab_lesson")).isGreaterThan(sql.indexOf("ADD COLUMN preview_ports"));
        assertThat(sql.indexOf("DROP COLUMN preview_port")).isGreaterThan(sql.indexOf("UPDATE lab_lesson"));
        // the label the migration writes is the one old releases read with
        assertThat(sql).contains("'" + com.cinx.learning.lab.domain.LabPreviewPort.DEFAULT_LABEL + "'");
    }
}
