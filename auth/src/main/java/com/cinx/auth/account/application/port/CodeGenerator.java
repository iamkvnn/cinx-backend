package com.cinx.auth.account.application.port;

/** Port: a fresh 6-digit code. */
public interface CodeGenerator {
    String next();
}
