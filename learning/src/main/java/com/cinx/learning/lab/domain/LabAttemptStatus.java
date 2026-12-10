package com.cinx.learning.lab.domain;

/** An attempt waits in the queue, runs in the runner, then ends DONE (graded) or ERROR (never graded). */
public enum LabAttemptStatus {
    QUEUED,
    RUNNING,
    DONE,
    ERROR
}
