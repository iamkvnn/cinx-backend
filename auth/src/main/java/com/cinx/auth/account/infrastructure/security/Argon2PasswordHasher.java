package com.cinx.auth.account.infrastructure.security;

import com.cinx.auth.account.domain.PasswordHasher;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

/** argon2id, 19 MiB, 2 passes, 1 lane (the OWASP minimum), salt and parameters inside the hash. */
@Component
class Argon2PasswordHasher implements PasswordHasher {
    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);

    @Override
    public String hash(String password) {
        return encoder.encode(password);
    }

    @Override
    public boolean matches(String password, String hash) {
        return encoder.matches(password, hash);
    }
}
