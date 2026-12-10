package com.cinx.auth.shared.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/** The Cinx apps that may sign in; the value becomes the token's {@code client_id}. */
public enum Client {
    WEB, MOBILE, ADMIN;

    @JsonValue
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    @JsonCreator
    public static Client fromValue(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
