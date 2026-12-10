package com.cinx.learning.shared.domain;

/** Stored by ordinal (lesson.lesson_type TINYINT): append new types, never reorder. */
public enum LessonType {
    VIDEO,
    ARTICLE,
    QUIZ,
    ASSIGNMENT,
    LAB;

    /** The minutes a study plan budgets for a lesson of this type when nothing measures it better. */
    public int defaultMinutes() {
        return switch (this) {
            case VIDEO, QUIZ -> 10;
            case ARTICLE -> 8;
            case ASSIGNMENT -> 30;
            case LAB -> 20;
        };
    }
}
