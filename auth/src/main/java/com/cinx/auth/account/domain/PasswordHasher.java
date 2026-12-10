package com.cinx.auth.account.domain;

/** Port: one-way password hashing (argon2id). Input is Unicode-normalized by the caller. */
public interface PasswordHasher {
    String hash(String password);

    boolean matches(String password, String hash);
}
