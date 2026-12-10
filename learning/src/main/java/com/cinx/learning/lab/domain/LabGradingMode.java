package com.cinx.learning.lab.domain;

/** How a lab is graded: IO compares a CODE lab's outputs with test cases; TESTS runs a PROJECT's unit tests; CHECKS runs an ENVIRONMENT's check scripts. */
public enum LabGradingMode {
    IO,
    TESTS,
    CHECKS
}
