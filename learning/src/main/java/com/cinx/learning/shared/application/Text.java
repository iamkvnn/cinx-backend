package com.cinx.learning.shared.application;

/** Blank-to-null helpers for request text, so a services' own copies do not drift apart. */
public final class Text {

    private Text() {
    }

    /** The trimmed value, or null when it is null or blank. */
    public static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** The value as given, or null when it is null or blank. */
    public static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
