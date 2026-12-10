package com.cinx.learning.lab.domain;

/** How an output is compared with the expected one. VALUE compares returned values structurally (FUNCTION); the others compare stdout (PROGRAM). */
public enum LabComparator {
    VALUE,
    EXACT,
    TOKENS,
    FLOAT
}
