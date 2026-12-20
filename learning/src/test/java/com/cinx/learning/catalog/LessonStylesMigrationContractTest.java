package com.cinx.learning.catalog;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LessonStylesMigrationContractTest {
    private static String migration() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V49__lesson_styles.sql"));
    }

    @Test
    void createsTheThreeTablesWithTheirKeys() throws Exception {
        String sql = migration();
        for (String table : new String[]{"instructor_brand_kit", "instructor_brand_template", "course_lesson_style"}) {
            assertThat(sql).contains("CREATE TABLE " + table + " (");
        }
        assertThat(sql).contains("PRIMARY KEY (user_id)");
        assertThat(sql).contains("PRIMARY KEY (id)");
        assertThat(sql).contains("PRIMARY KEY (course_id)");
    }

    @Test
    void keepsEveryColumnTheEntitiesRelyOn() throws Exception {
        String sql = migration();
        for (String column : new String[]{"display_name", "logo_light_key", "logo_dark_key", "brand_color", "accent_color", "version BIGINT NOT NULL",
                "source_key", "status", "failure_code", "aspect", "layouts_json JSON", "mapping_json JSON", "theme_json JSON",
                "replaced_fonts_json JSON", "warnings_json JSON", "version INT NOT NULL", "source", "spec_json JSON NOT NULL",
                "template_id", "updated_by", "created_at", "updated_at"}) {
            assertThat(sql).contains("  " + column);
        }
    }

    @Test
    void addsTheStyleSnapshotToTheBuildTable() throws Exception {
        String sql = migration();
        assertThat(sql).contains("ALTER TABLE ai_lesson_build ADD COLUMN style_snapshot JSON NULL;");
        assertThat(sql).contains("ALTER TABLE ai_lesson_build ADD COLUMN style_version INT NULL;");
    }

    @Test
    void isTheNextVersionAfterTheHighestOneBefore() throws Exception {
        try (var files = Files.list(Path.of("src", "main", "resources", "db", "migration"))) {
            var versions = files.map(path -> path.getFileName().toString()).filter(name -> name.matches("V\\d+__.*\\.sql"))
                    .map(name -> Integer.parseInt(name.substring(1, name.indexOf("__")))).toList();
            assertThat(versions).doesNotHaveDuplicates().contains(48, 49);
        }
    }
}
