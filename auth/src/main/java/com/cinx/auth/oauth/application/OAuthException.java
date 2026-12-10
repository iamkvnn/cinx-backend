package com.cinx.auth.oauth.application;

import org.springframework.http.HttpStatus;

/** An RFC 6749 error: {@code error} and {@code error_description} in a bare JSON body. */
public class OAuthException extends RuntimeException {
    private final HttpStatus status;
    private final String error;

    public OAuthException(HttpStatus status, String error, String description) {
        super(description);
        this.status = status;
        this.error = error;
    }

    public HttpStatus status() { return status; }

    public String error() { return error; }
}
