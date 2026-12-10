package com.cinx.learning.catalog;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class AiLessonBuildMigrationContractTest {
    private static String migration() throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", "V46__ai_lesson_builds.sql"));
    }

    @Test
    void createsTheBuildTableAndTheMinuteLedgerTables() throws Exception {
        String sql = migration();
        for (String table : new String[]{"ai_lesson_build", "learning_ai_video_minute_usage", "learning_ai_video_minute_hold"}) {
            assertThat(sql).contains("CREATE TABLE " + table + " (");
        }
    }

    @Test
    void keepsEveryColumnTheEntityAndTheServiceRelyOn() throws Exception {
        String sql = migration();
        for (String column : new String[]{"course_id", "lesson_id", "kind", "status", "percent", "draft_id", "draft_version", "voice",
                "language", "estimated_seconds", "duration_seconds", "held_minutes", "charged_minutes", "pdf_key", "video_key",
                "subtitles_key", "pptx_key", "renderer_version", "error", "created_by", "updated_by", "created_at", "updated_at",
                "finished_at", "attached_at", "attached_lesson_id", "version BIGINT NOT NULL"}) {
            assertThat(sql).contains("  " + column);
        }
    }

    @Test
    void indexesTheListAndThePurgeAndAllowsOneActiveBuildPerLesson() throws Exception {
        String sql = migration();
        assertThat(sql).contains("KEY idx_ai_lesson_build_lesson_created (lesson_id, created_at)");
        assertThat(sql).contains("KEY idx_ai_lesson_build_status_finished (status, finished_at)");
        assertThat(sql).contains("UNIQUE KEY uk_ai_lesson_build_active_lesson (active_lesson_id)");
        assertThat(sql).contains("IF(status IN ('QUEUED', 'RUNNING'), lesson_id, NULL)");
    }

    @Test
    void ledgerTablesAreShapedLikeTheSubtitleOnes() throws Exception {
        String sql = migration();
        assertThat(sql).contains("PRIMARY KEY (user_id, period_key)");
        assertThat(sql).contains("build_id VARCHAR(36) NOT NULL");
        assertThat(sql).contains("PRIMARY KEY (build_id)");
    }

    @Test
    void labelsVideoAndArticleLessonsFalseByDefault() throws Exception {
        String sql = migration();
        for (String table : new String[]{"video_lesson", "article_lesson"}) {
            assertThat(sql).contains("ALTER TABLE " + table + " ADD COLUMN ai_assisted BOOLEAN NOT NULL DEFAULT FALSE;");
        }
    }
}
