package com.cinx.auth.shared.application;

import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A sign-in failure with the contract's problem code (for example {@code CODE_EXPIRED}) and its extra properties.
 * Services run with {@code noRollbackFor} this type, so counters changed before the throw (attempts, locks) persist.
 */
public class AuthException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> properties;

    public AuthException(HttpStatus status, String code, String detail) {
        this(status, code, detail, Map.of());
    }

    public AuthException(HttpStatus status, String code, String detail, Map<String, Object> properties) {
        super(detail);
        this.status = status;
        this.code = code;
        this.properties = new LinkedHashMap<>(properties);
    }

    public HttpStatus status() { return status; }

    public String code() { return code; }

    public Map<String, Object> properties() { return properties; }
}
