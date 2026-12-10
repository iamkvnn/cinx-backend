package com.cinx.learning.catalog;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class InstructorVoiceMigrationContractTest {
    @Test
    void keepsOneRowPerUserWithEveryColumnTheEntityRelyesOn() throws Exception {
        String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V47__instructor_voice.sql"));

        assertThat(sql).contains("CREATE TABLE instructor_voice (");
        assertThat(sql).contains("PRIMARY KEY (user_id)");
        for (String column : new String[]{"user_id", "sample_key", "consent_text", "status", "sample_build_id", "preview_key", "error",
                "created_at", "updated_at"}) {
            assertThat(sql).contains("  " + column + " ");
        }
        assertThat(sql).contains("KEY idx_instructor_voice_sample_build (sample_build_id)");
    }
}
