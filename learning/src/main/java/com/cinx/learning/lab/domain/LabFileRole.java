package com.cinx.learning.lab.domain;

/**
 * What a project file is for. EDITABLE: the learner edits it; READ_ONLY: shown, locked; VISIBLE_TEST: shown, runs on a
 * RUN; HIDDEN_TEST: never leaves the server; STACK: config the stack owns, locked for author and learner alike.
 */
public enum LabFileRole {
    EDITABLE,
    READ_ONLY,
    VISIBLE_TEST,
    HIDDEN_TEST,
    STACK;

    public boolean isTest() {
        return this == VISIBLE_TEST || this == HIDDEN_TEST;
    }

    /** Files the runner lays over an attempt's own files */
    public boolean isFixed() {
        return this != EDITABLE;
    }
}
