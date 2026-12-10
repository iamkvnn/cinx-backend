package com.cinx.learning.catalog.domain;

/** Where an instructor's recorded voice stands: waiting for the preview sentence, usable, or failed. */
public enum InstructorVoiceStatus {
    PROCESSING, READY, FAILED
}
