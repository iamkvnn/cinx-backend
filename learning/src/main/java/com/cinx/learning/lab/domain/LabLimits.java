package com.cinx.learning.lab.domain;

/** The bounds a lab draft is held to (plan § Decisions › Limits; the Studio's fields use the same ranges). */
public final class LabLimits {
    public static final int MAX_SOURCE_BYTES = 64 * 1024;
    public static final int MAX_STATEMENT_BYTES = 64 * 1024;
    public static final int MAX_CASE_BYTES = 64 * 1024;
    public static final int MAX_CASES = 50;
    public static final int MAX_HINTS = 10;
    public static final int MAX_HINT_CHARS = 2000;
    public static final int MAX_CASE_NAME_CHARS = 120;
    public static final int MAX_PARAMS = 8;
    public static final int MAX_IDENTIFIER_CHARS = 40;
    public static final int MIN_TIME_LIMIT_MS = 500;
    public static final int MAX_TIME_LIMIT_MS = 10_000;
    public static final int MIN_MEMORY_MB = 32;
    public static final int MAX_MEMORY_MB = 1024;
    public static final int MIN_ESTIMATED_MINUTES = 5;
    public static final int MAX_ESTIMATED_MINUTES = 240;
    public static final int MIN_WEIGHT = 1;
    public static final int MAX_WEIGHT = 10;
    public static final int MAX_SUBMISSIONS = 100;

    private LabLimits() {
    }
}
