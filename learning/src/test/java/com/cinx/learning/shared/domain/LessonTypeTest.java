package com.cinx.learning.shared.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LessonTypeTest {
    @Test
    void ordinalsMatchTheStoredTinyintValues() {
        // lesson.lesson_type stores the ordinal: a reorder would change every stored lesson's type
        assertThat(LessonType.values()).containsExactly(
                LessonType.VIDEO, LessonType.ARTICLE, LessonType.QUIZ, LessonType.ASSIGNMENT, LessonType.LAB);
        assertThat(LessonType.LAB.ordinal()).isEqualTo(4);
    }
}
