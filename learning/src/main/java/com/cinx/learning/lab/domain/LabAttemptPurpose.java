package com.cinx.learning.lab.domain;

/** Why code runs: a learner's RUN or SUBMIT, or a step of the instructor's check (EXPECTED fills expected outputs from the reference solution). */
public enum LabAttemptPurpose {
    RUN,
    SUBMIT,
    EXPECTED,
    VALIDATE_STARTER,
    VALIDATE_SOLUTION,
    /** An ENVIRONMENT's check on a throwaway machine: setup, every check fails, every solve script, every check passes */
    VALIDATE_ENVIRONMENT
}
