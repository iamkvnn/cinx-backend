package com.cinx.learning.lab.domain;

/** ENVIRONMENT: a port of the machine the learner opens as a preview tab, named by {@code label}. */
public record LabPreviewPort(int port, String label) {
    /** The tab name of a port stored before ports had labels. */
    public static final String DEFAULT_LABEL = "Xem trước";
}
