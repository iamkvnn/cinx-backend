package com.cinx.reporting.analytics.domain;

/** An event that breaks the dictionary. */
public class InvalidProductEventException extends RuntimeException {
    public InvalidProductEventException(String message) {
        super(message);
    }
}
