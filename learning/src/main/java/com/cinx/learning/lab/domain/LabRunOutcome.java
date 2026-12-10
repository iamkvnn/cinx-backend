package com.cinx.learning.lab.domain;

/**
 * OK: the cases or tests ran (each has its own status). COMPILE_ERROR is CODE's, BUILD_ERROR and TIME_LIMIT are PROJECT's:
 * the build or test collection failed, or the whole run passed its limit. INTERNAL_ERROR is the runner's failure, never the code's.
 */
public enum LabRunOutcome {
    OK,
    COMPILE_ERROR,
    BUILD_ERROR,
    TIME_LIMIT,
    /** ENVIRONMENT: the session's machine no longer exists, so nothing was graded */
    SESSION_GONE,
    INTERNAL_ERROR
}
