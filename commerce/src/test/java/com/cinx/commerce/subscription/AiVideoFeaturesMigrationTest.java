package com.cinx.commerce.subscription;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** AI lesson exports as the operator set them: Studio only, 120 AI video minutes a month, 20 minutes per video. */
class AiVideoFeaturesMigrationTest {
    private static String read(String file) throws Exception {
        return Files.readString(Path.of("src", "main", "resources", "db", "migration", file));
    }

    @Test
    void registersTheThreeKeysAndGrantsOnlyStudio() throws Exception {
        String sql = read("V23__ai_video_features.sql");

        assertThat(sql).contains("('learning.instructor.ai-video.minutes', 'learning', 'QUOTA', 'MINUTE', 'CALENDAR_MONTH', 1, 1)",
                "('learning.instructor.ai-video.max-minutes', 'learning', 'LIMIT', NULL, NULL, 1, 1)",
                "('learning.instructor.ai-slides', 'learning', 'BOOLEAN', NULL, NULL, 1, 1)",
                "'INSTRUCTOR_STUDIO', 'learning.instructor.ai-video.minutes', 'QUOTA', NULL, 120, 0",
                "'INSTRUCTOR_STUDIO', 'learning.instructor.ai-video.max-minutes', 'LIMIT', NULL, 20, 0",
                "'INSTRUCTOR_STUDIO', 'learning.instructor.ai-slides', 'BOOLEAN', 1",
                "'INSTRUCTOR_PRO', 'learning.instructor.ai-slides', 'BOOLEAN', 0",
                "'INSTRUCTOR_PRO', 'learning.instructor.ai-video.minutes', 'QUOTA', NULL, 0, 0");
        assertThat(Files.readString(Path.of("..", "contracts", "entitlements", "cinx-features.yaml")))
                .contains("key: learning.instructor.ai-video.minutes\n    owner: learning\n    valueType: QUOTA\n    unit: MINUTE",
                        "key: learning.instructor.ai-video.max-minutes\n    owner: learning\n    valueType: LIMIT",
                        "key: learning.instructor.ai-slides\n    owner: learning\n    valueType: BOOLEAN");
    }
}
