package com.cinx.auth.oauth.application;

/** Port: argon2id for service-client secrets. */
public interface ClientSecretHasher {
    String hash(String secret);

    boolean matches(String secret, String hash);
}
